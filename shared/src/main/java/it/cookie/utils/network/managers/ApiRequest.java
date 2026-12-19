package it.cookie.utils.network.managers;

import java.net.URLEncoder;                      // codifica i valori dei parametri per l'URL (spazi, lettere accentate, ecc.)
import java.nio.charset.StandardCharsets;        // charset UTF-8, richiesto da URLEncoder
import java.util.Collections;                    // serve per rendere la mappa dei parametri immutabile
import java.util.LinkedHashMap;                  // mappa che conserva l'ordine in cui inserisco i parametri
import java.util.Map;
import java.util.stream.Collectors;              // serve per unire i parametri in una stringa

/**
 * Descrizione di una richiesta HTTP. Non contiene l'HttpRequest vero:
 * quello viene costruito dal RequestDispatcher al momento dell'invio.
 */
public final class ApiRequest {                  // final: la descrizione non deve poter essere estesa

    /** Livelli di priorità. L'ordine di dichiarazione conta: HIGH ha ordinal 0, quindi esce prima. */
    public enum Priority { HIGH, NORMAL, LOW }

    private final String method;                 // verbo HTTP: "GET", "POST", ...
    private final String path;                   // percorso sul server, es. "/api/Items/GetItems"
    private final Map<String, String> query;     // parametri dell'URL, es. name=martello, quantity=2
    private final String body;                   // corpo JSON per POST/PUT; null per le GET
    private final Priority priority;             // con quale priorità entra in coda
    private final String group;                  // nome del gruppo, serve a cancelGroup per annullare richieste correlate
    private final boolean requiresAuth;          // true se serve il JWT; false per il login

    /** Costruttore privato: si crea solo tramite Builder (ApiRequest.get / ApiRequest.post). */
    private ApiRequest(Builder b) {
        this.method = b.method;                  // copio il metodo dal builder
        this.path = b.path;                      // copio il percorso
        // copia immutabile che mantiene l'ordine: nessuno può modificare i parametri dopo build()
        this.query = Collections.unmodifiableMap(new LinkedHashMap<>(b.query));
        this.body = b.body;                      // copio il body (può essere null)
        this.priority = b.priority;              // copio la priorità
        this.group = b.group;                    // copio il gruppo (può essere null)
        this.requiresAuth = b.requiresAuth;      // copio il flag di autenticazione
    }

    /** Inizia la costruzione di una GET verso il percorso indicato. */
    public static Builder get(String path) {
        return new Builder("GET", path, null);   // le GET non hanno body
    }

    /** Inizia la costruzione di una POST con il body JSON indicato. */
    public static Builder post(String path, String jsonBody) {
        return new Builder("POST", path, jsonBody);
    }

    // ----- getter: il dispatcher li usa per leggere la descrizione -----

    public String method()                 { return method; }        // restituisce il verbo HTTP
    public String path()                   { return path; }          // restituisce il percorso
    public Map<String, String> query()     { return query; }         // restituisce i parametri (sola lettura)
    public String body()                   { return body; }          // restituisce il body, o null
    public Priority priority()             { return priority; }      // restituisce la priorità
    public String group()                  { return group; }         // restituisce il gruppo, o null
    public boolean requiresAuth()          { return requiresAuth; }  // dice se serve il JWT

    /**
     * Costruisce la parte "?k=v&k2=v2" dell'URL, con i valori codificati.
     * Restituisce stringa vuota se non ci sono parametri.
     */
    String queryString() {
        if (query.isEmpty()) return "";          // nessun parametro: niente "?" né "&"
        return query.entrySet().stream()         // scorro tutte le coppie nome-valore
            .map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))  // ogni coppia diventa "nome=valore" codificato
            .collect(Collectors.joining("&", "?", ""));                 // le unisce con "&", aggiungendo "?" davanti e nulla in fondo
    }

    /** Codifica un testo per l'URL (es. spazi diventano "+", "à" diventa "%C3%A0"). */
    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** Costruisce una ApiRequest passo passo. Ogni metodo restituisce il builder, così si può concatenare. */
    public static final class Builder {
        private final String method;             // verbo HTTP scelto da get() o post()
        private final String path;               // percorso scelto da get() o post()
        private final String body;               // body scelto da post(), null per le get()
        private final Map<String, String> query = new LinkedHashMap<>(); // parametri, nell'ordine in cui li aggiungo
        private Priority priority = Priority.NORMAL;  // di default la richiesta è NORMAL
        private String group;                    // di default nessun gruppo
        private boolean requiresAuth = true;     // di default serve il login (il JWT)

        /** Costruttore privato: il Builder si crea solo tramite get() o post(). */
        private Builder(String method, String path, String body) {
            this.method = method;                // salvo il verbo
            this.path = path;                    // salvo il percorso
            this.body = body;                    // salvo il body
        }

        /** Aggiunge un parametro all'URL. Se il valore è null o vuoto, il parametro viene saltato. */
        public Builder param(String name, Object value) {
            if (value != null) {                 // ignoro i null: es. un nome non inserito dall'utente
                String s = value.toString();     // converto il valore in testo (numeri, boolean, ecc.)
                if (!s.isEmpty()) query.put(name, s); // aggiungo solo se il testo non è vuoto
            }
            return this;                         // restituisco il builder per poter concatenare altre chiamate
        }

        /** Imposta la priorità della richiesta. */
        public Builder priority(Priority priority) {
            this.priority = priority;            // sovrascrivo la priorità di default
            return this;                         // restituisco il builder
        }

        /** Assegna la richiesta a un gruppo, così cancelGroup può annullarla insieme alle altre dello stesso gruppo. */
        public Builder group(String group) {
            this.group = group;                  // salvo il nome del gruppo
            return this;                         // restituisco il builder
        }

        /** Segna la richiesta come "non serve login": il JWT non verrà inviato (es. per il login stesso). */
        public Builder noAuth() {
            this.requiresAuth = false;           // disattivo il controllo di autenticazione
            return this;                         // restituisco il builder
        }

        /** Chiude la costruzione e crea la ApiRequest finale, immutabile. */
        public ApiRequest build() {
            return new ApiRequest(this);         // passo il builder al costruttore privato
        }
    }
}