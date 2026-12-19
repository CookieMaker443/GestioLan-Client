package it.cookie.utils.network.user;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;

import com.fasterxml.jackson.core.JsonProcessingException;   // eccezione lanciata se la serializzazione JSON fallisce
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import it.cookie.utils.interfaces.observer.Subject;
import it.cookie.utils.network.managers.ApiRequest;         // descrizione della richiesta di login
import it.cookie.utils.network.managers.ApiResult;          // esito tipizzato della richiesta
import it.cookie.utils.network.managers.RequestDispatcher;  // unico punto di uscita verso il server

public class UserNetController extends Subject {

    // Parser JSON: serializza le credenziali e legge la risposta del login
    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    // Nome del gruppo: serve a cancelGroup per annullare un login ancora in corso
    private static final String LOGIN_GROUP = "login";

    // Dove eseguire il codice che aggiorna la UI. Va impostato dal progetto desktop all'avvio.
    private Executor uiExecutor = null;

    // Singleton, come ItemNetController
    private static UserNetController istance;

    private UserNetController() {}

    public static synchronized UserNetController getInstance() {
        if (istance == null) {
            istance = new UserNetController();
        }
        return istance;
    }

    // Imposta il thread della UI, es. setUiExecutor(Platform::runLater)
    public void setUiExecutor(Executor uiExecutor) {
        this.uiExecutor = Objects.requireNonNull(uiExecutor);
    }

    // Restituisce l'executor della UI, oppure lancia un errore esplicito se non è stato impostato
    private Executor requireUiExecutor() {
        if (uiExecutor == null) {
            throw new IllegalStateException("setUiExecutor non chiamato: la UI non può essere aggiornata");
        }
        return uiExecutor;
    }

    // Salva i dati nel SessionManager tramite l'Observer
    public void UserLogin(String username, String password) {
        // controllo subito l'executor, così l'errore compare qui e non dentro un callback
        Executor ui = requireUiExecutor();

        // costruisco il corpo JSON con le credenziali
        String jsonBody;
        try {
            Map<String, String> credentials = new HashMap<>();   // mappa chiave-valore per il JSON
            credentials.put("username", username);               // nome utente
            credentials.put("password", password);               // password
            jsonBody = objectMapper.writeValueAsString(credentials); // trasformo la mappa in testo JSON
        } catch (JsonProcessingException e) {
            // non dovrebbe mai succedere con due stringhe, ma se succede lo segnalo alla UI
            e.printStackTrace();
            ui.execute(() -> Notify(MessageText.unknown("Errore interno")));
            return;
        }

        // descrivo la richiesta di login
        ApiRequest request = ApiRequest.post("/api/Users/Login", jsonBody)
                .noAuth()                              // il login non ha ancora il JWT: niente Authorization
                .priority(ApiRequest.Priority.HIGH)    // il login non aspetta dietro le ricerche
                .group(LOGIN_GROUP)                    // appartiene al gruppo "login"
                .build();

        RequestDispatcher dispatcher = RequestDispatcher.getInstance();
        dispatcher.cancelGroup(LOGIN_GROUP);           // se un login precedente è ancora in corso, lo annullo

        // invio: il callback arriva su un thread di rete, quindi passo il lavoro alla UI
        dispatcher.submit(request)
                .thenAccept(result -> ui.execute(() -> handleLoginResult(result)));
    }

    // Traduce l'esito del login in una notifica per la UI
    private void handleLoginResult(ApiResult result) {
        switch (result.status()) {
            case OK -> handleSuccessfulLogin(result.body());   // 2xx: leggo utente e token
            case CANCELLED -> { /* ignorato: c'è un tentativo di login più recente */ }
            case UNAUTHORIZED -> {                             // 401 dal server: credenziali errate
                logFailure(result);
                Notify(MessageText.known("login.INVALID_CREDENTIALS"));
            }
            case HTTP_ERROR -> handleHttpError(result);        // altri codici HTTP (403, 3xx, 5xx, ...)
            case TIMEOUT -> Notify(MessageText.known("login.SERVER_TIMEOUT"));
            case UNREACHABLE -> Notify(MessageText.known("login.SERVER_UNREACHABLE"));
            case SSL_UNTRUSTED -> Notify(MessageText.known("login.CERT_UNTRUSTED"));   // certificato non fidato
            case SSL_ERROR -> Notify(MessageText.known("login.SSL_ERROR"));            // altro problema TLS
            default -> Notify(MessageText.unknown("Errore di rete"));                  // NETWORK_ERROR e casi imprevisti
        }
    }

    // Gestisce le risposte HTTP diverse da 2xx e da 401
    private void handleHttpError(ApiResult result) {
        int status = result.httpStatus();
        logFailure(result);

        if (status == 403) {
            // account non autorizzato: per l'utente è come credenziali errate
            Notify(MessageText.known("login.INVALID_CREDENTIALS"));
        } else if (status >= 500) {
            // errore lato server: l'utente non può risolverlo riscrivendo la password
            Notify(MessageText.known("login.SERVER_ERROR"));
        } else if (status >= 300 && status < 400) {
            // redirect (es. proxy che forza https): il client ha chiamato l'URL sbagliato
            Notify(MessageText.known("login.UNEXPECTED_REDIRECT"));
        } else {
            // qualunque altro codice: mostro solo il numero, non l'HTML del server
            Notify(MessageText.unknown("HTTP " + status));
        }
    }

    // Scrive nel log lo stato e il body del server, per il debug
    private void logFailure(ApiResult result) {
        System.err.println("Errore Login: " + result.httpStatus() + " - " + result.body());
    }

    // Legge la risposta 2xx: la risposta ha due parti separate, "user" e "token"
    private void handleSuccessfulLogin(String responseBody) {
        try {
            LoginResponse loginResponse = objectMapper.readValue(responseBody, LoginResponse.class);

            user loggedUser = loginResponse.getUserData();
            String token = loginResponse.getToken();

            // se manca qualcosa il login non è utilizzabile
            if (loggedUser == null || token == null || token.isBlank()) {
                System.err.println("Login riuscito ma risposta incompleta");
                Notify(MessageText.known("login.ParsingError"));
                return;
            }

            // il token non sta dentro l'oggetto user nel JSON: lo imposto qui
            loggedUser.setJWT(token);

            // notifico l'utente: SessionManager lo riceve tramite l'Observer e salva la sessione
            Notify(loggedUser);

            // la sessione è ora attiva: sblocco le richieste che richiedono login
            // (funziona solo se la notifica sopra arriva a SessionManager in modo sincrono)
            RequestDispatcher.getInstance().unblockAuth();

            System.out.println("Login effettuato con successo!");
        } catch (Exception e) {
            System.err.println("Errore nel parsing della risposta: " + e.getMessage());
            Notify(MessageText.known("login.ParsingError"));
        }
    }

    public void UserRegister() {}

    public void UserDelete() {}

    public void UserModify(user user) {
        // #TODO: qui chiama il notify per aggiornare i dati
        Notify(user);
    }
}