package it.cookie.utils.network.managers;

/**
 * Esito di una richiesta. È un "record": una classe piccola con campi immutabili
 * e metodi di accesso generati automaticamente (status(), httpStatus(), body()).
 */
public record ApiResult(Status status, int httpStatus, String body) {
    //                  ^ esito ad alto livello (es. OK, TIMEOUT)
    //                                ^ codice HTTP ricevuto dal server, 0 se non c'è stata risposta
    //                                                   ^ testo della risposta del server, null se non c'è

    /** Tutti gli esiti possibili. I controller li traducono in chiavi per la UI. */
    public enum Status {
        OK,               // risposta 2xx: successo
        HTTP_ERROR,       // il server ha risposto con un errore (404, 500, ...)
        UNAUTHORIZED,     // 401: token scaduto o non valido, oppure blocco dopo un 401 precedente
        NOT_LOGGED_IN,    // richiesta che serve login, ma l'utente non è loggato: non inviata
        TIMEOUT,          // il server non ha risposto entro il tempo massimo
        UNREACHABLE,      // server non raggiungibile (IP sbagliato, server spento)
        NETWORK_ERROR,    // altro errore di rete o URL non valida
        CANCELLED,        // richiesta annullata da cancelGroup prima di avere una risposta
        SSL_UNTRUSTED,    // certificato non fidato (SSLHandshakeException)
        SSL_ERROR         // altro errore TLS (SSLException)
    }

    /** Crea un esito senza codice HTTP né body: utile per errori di rete o annullamenti. */
    public static ApiResult of(Status status) {
        return new ApiResult(status, 0, null);   // httpStatus 0 e body null perché non c'è stata risposta
    }

    /** Scorciatoia per sapere se la richiesta è andata a buon fine. */
    public boolean isOk() {
        return status == Status.OK;              // true solo per lo stato OK
    }
}