package it.cookie.utils.network.managers;

import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;

import it.cookie.utils.network.managers.ApiResult.Status;

/**
 * Unico punto di uscita verso il server.
 * Gestisce coda con priorità, rate limiting, limite di richieste in volo,
 * cancellazione per gruppo e blocco dopo 401.
 */
public final class RequestDispatcher {

    // ================= COSTANTI E LIMITI =================

    /** Valore iniziale del limite di partenze al secondo. */
    private static final int DEFAULT_MAX_PER_SECOND = 50;

    /** Valore iniziale del limite di richieste in volo contemporaneamente. */
    private static final int DEFAULT_MAX_CONCURRENT = 8;

    /** Limite di partenze al secondo attualmente in uso. volatile: scritto da un thread e letto da un altro. */
    private volatile int maxPerSecond = DEFAULT_MAX_PER_SECOND;

    /** Distanza minima in nanosecondi tra due partenze: 1 secondo diviso maxPerSecond. Letta dal thread di dispatch. */
    private volatile long minIntervalNanos = TimeUnit.SECONDS.toNanos(1) / DEFAULT_MAX_PER_SECOND;

    /**
     * Posti disponibili per le richieste in volo.
     * Non lo sostituisco mai con uno nuovo: se lo facessi, le richieste già in volo
     * rilascerebbero il posto sul semaforo sbagliato.
     */
    private final Semaphore concurrency = new Semaphore(DEFAULT_MAX_CONCURRENT);

    /** Oggetto usato come lucchetto per proteggere maxConcurrent e permitsToRetire. */
    private final Object permitLock = new Object();

    /** Limite attuale di richieste in volo. Accesso sempre dentro permitLock. */
    private int maxConcurrent = DEFAULT_MAX_CONCURRENT;

    /**
     * Quanti posti devono sparire quando si liberano.
     * Serve quando si abbassa il limite mentre ci sono richieste in volo: quelle finiscono normalmente,
     * ma il loro posto non torna disponibile. Accesso sempre dentro permitLock.
     */
    private int permitsToRetire = 0;

    /** Client HTTP condiviso da tutte le richieste. */
    private final HttpClient httpClient = HttpClient.newHttpClient();

    /**
     * Coda con priorità: prima HIGH, poi NORMAL, poi LOW.
     * A parità di priorità vince la richiesta arrivata prima (seq più basso).
     */
    private final PriorityBlockingQueue<Pending> queue = new PriorityBlockingQueue<>(64,
            Comparator.comparingInt((Pending p) -> p.request.priority().ordinal())
                      .thenComparingLong(p -> p.seq));

    /** Richieste non ancora concluse (in coda, in attesa di un posto o in volo). Serve a cancelGroup. */
    private final Set<Pending> alive = ConcurrentHashMap.newKeySet();

    /** Contatore che numera le richieste in ordine di arrivo. */
    private final AtomicLong sequence = new AtomicLong();

    /** true dopo un 401: le richieste che richiedono login vengono completate subito con UNAUTHORIZED. */
    private final AtomicBoolean authBlocked = new AtomicBoolean(false);

    /** Istante (nanoTime) da cui è permessa la prossima partenza. Usata solo dal thread di dispatch. */
    private long nextSlotNanos = 0;

    private static RequestDispatcher instance;

    private RequestDispatcher() {
        // Thread dedicato che prende le richieste dalla coda e le invia
        Thread thread = new Thread(this::dispatchLoop, "RequestDispatcher");
        // Daemon: non impedisce la chiusura dell'applicazione
        thread.setDaemon(true);
        thread.start();
    }

    /** Restituisce l'unica istanza. synchronized evita di crearne due se chiamato da thread diversi. */
    public static synchronized RequestDispatcher getInstance() {
        if (instance == null) {
            instance = new RequestDispatcher();
        }
        return instance;
    }

    // ================= SETTER DEI LIMITI =================

    /**
     * Cambia il numero massimo di partenze al secondo.
     * Ha effetto dalla prossima partenza.
     */
    public void setMaxPerSecond(int newMax) {
        // zero o negativo non avrebbe senso, e darebbe divisione per zero
        if (newMax < 1) {
            throw new IllegalArgumentException("maxPerSecond deve essere >= 1");
        }
        maxPerSecond = newMax;
        // distanza minima tra due partenze: 1 secondo diviso il nuovo limite
        minIntervalNanos = TimeUnit.SECONDS.toNanos(1) / newMax;
    }

    /**
     * Cambia il numero massimo di richieste in volo contemporaneamente.
     * Se aumenta, i nuovi posti sono subito disponibili.
     * Se diminuisce, le richieste in volo finiscono normalmente, ma il loro posto
     * non torna disponibile: il limite scende senza annullare nulla.
     */
    public void setMaxConcurrent(int newMax) {
        if (newMax < 1) {
            throw new IllegalArgumentException("maxConcurrent deve essere >= 1");
        }
        synchronized (permitLock) {
            // differenza rispetto al limite attuale: positiva se aumenta, negativa se diminuisce
            int delta = newMax - maxConcurrent;
            maxConcurrent = newMax;

            if (delta > 0) {
                // aumento: prima recupero i posti che erano in attesa di sparire...
                int cancelled = Math.min(permitsToRetire, delta);
                permitsToRetire -= cancelled;
                // ...e aggiungo al semaforo solo quelli che mancano davvero
                concurrency.release(delta - cancelled);

            } else if (delta < 0) {
                int toRemove = -delta;
                // riduzione: tolgo subito i posti liberi dal semaforo (drainPermits li svuota tutti)
                int free = concurrency.drainPermits();
                int removedNow = Math.min(free, toRemove);
                // rimetto nel semaforo i liberi che non devo togliere
                concurrency.release(free - removedNow);
                // i posti che restano da togliere spariranno quando si libereranno (vedi releaseSlot)
                permitsToRetire += toRemove - removedNow;
            }
        }
    }

    // ================= API PUBBLICA =================

    /** Accoda una richiesta. Il future si completa sempre, senza mai lanciare eccezioni. */
    public CompletableFuture<ApiResult> submit(ApiRequest request) {
        // numera la richiesta per mantenere l'ordine di arrivo a parità di priorità
        Pending p = new Pending(request, sequence.incrementAndGet());
        // la registro tra le richieste vive, così cancelGroup può trovarla
        alive.add(p);
        // quando il future si conclude (in qualunque modo), la tolgo dall'elenco
        p.future.whenComplete((r, e) -> alive.remove(p));
        // la metto in coda: il thread di dispatch la prenderà quando è il suo turno
        queue.add(p);
        // il chiamante riceve il future e lo usa per sapere l'esito
        return p.future;
    }

    /**
     * Invia più richieste insieme.
     * I risultati sono nello stesso ordine delle richieste inviate, non in quello di arrivo.
     */
    public CompletableFuture<List<ApiResult>> submitAll(List<ApiRequest> requests) {
        // invia ogni richiesta e raccoglie i future in una lista, nello stesso ordine
        List<CompletableFuture<ApiResult>> futures = requests.stream()
                .map(this::submit)
                .toList();
        // allOf si completa quando tutti i future sono completati
        return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                // a quel punto leggo i risultati nell'ordine originale (join non lancia eccezioni)
                .thenApply(v -> futures.stream().map(CompletableFuture::join).toList());
    }

    /**
     * Annulla tutte le richieste dei gruppi indicati, sia in coda sia in volo.
     * Ritorna quante ne ha annullate.
     */
    public int cancelGroup(String... groups) {
        // copio i nomi dei gruppi in un set per poter controllare velocemente l'appartenenza
        Set<String> wanted = new HashSet<>(Arrays.asList(groups));
        int count = 0;
        for (Pending p : alive) {
            String g = p.request.group();
            // complete() restituisce true solo se la richiesta non era ancora conclusa:
            // così conto solo quelle che ho annullato davvero
            if (g != null && wanted.contains(g)
                    && p.future.complete(ApiResult.of(Status.CANCELLED))) {
                count++;
            }
        }
        if (count > 0) {
            // TODO: notificare chi ascolta "count richieste abortite" (es. un NotifierManager)
        }
        return count;
    }

    /** Da chiamare dopo un login riuscito: riabilita le richieste che richiedono login. */
    public void unblockAuth() {
        authBlocked.set(false);
    }

    // ================= THREAD DI DISPATCH =================

    /** Ciclo di dispatch: un errore su una singola richiesta non deve far morire il thread. */
    private void dispatchLoop() {
        while (true) {
            Pending p;
            try {
                p = queue.take();                        // aspetta la prossima richiesta
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();      // interruzione voluta: esco dal ciclo
                return;
            }
            try {
                dispatchOne(p);                          // gestisce una singola richiesta
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();      // interruzione mentre aspettavo un posto o uno slot
                return;
            } catch (RuntimeException e) {
                // errore imprevisto su questa richiesta: la fallisco e il loop continua
                System.err.println("RequestDispatcher: errore imprevisto: " + e);
                p.future.complete(ApiResult.of(Status.NETWORK_ERROR));
            }
        }
    }

    /** Gestisce una richiesta: controlli, posto, slot di partenza, invio. */
    private void dispatchOne(Pending p) throws InterruptedException {
        // annullata mentre era in coda: non serve più
        if (p.future.isDone()) return;

        ApiRequest req = p.request;
        String jwt = null;
        if (req.requiresAuth()) {
            // dopo un 401 la sessione è scaduta: fallisco subito senza inviare
            if (authBlocked.get()) {
                p.future.complete(ApiResult.of(Status.UNAUTHORIZED));
                return;
            }
            // leggo il JWT una sola volta: quello che leggo è quello che invio e che controllo dopo
            jwt = SessionManager.getInstance().getJWT();
            if (jwt == null) {
                p.future.complete(ApiResult.of(Status.NOT_LOGGED_IN));
                return;
            }
        }

        concurrency.acquire();                // prendo un posto tra le richieste in volo
        boolean sent = false;                 // diventa true solo se la richiesta è partita davvero
        try {
            waitRateSlot();                   // aspetto il mio slot di partenza
            if (p.future.isDone()) return;    // annullata mentre aspettavo: il finally restituisce il posto
            send(p, jwt);                     // da qui in poi il posto lo restituisce la risposta HTTP
            sent = true;
        } finally {
            if (!sent) releaseSlot();         // nessuna richiesta partita: restituisco il posto
        }
    }

    /** Invia la richiesta in modo asincrono. Se la costruzione fallisce, l'eccezione risale a dispatchOne. */
    private void send(Pending p, String jwt) {
        HttpRequest httpRequest = buildHttpRequest(p.request, jwt);
        httpClient.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofString())
                .whenComplete((response, ex) -> {
                    releaseSlot();                // il server ha risposto (o c'è stato un errore): il posto torna libero
                    if (ex != null) {
                        p.future.complete(fromError(ex));
                    } else {
                        p.future.complete(fromResponse(response, jwt));
                    }
                });
    }

    /** Aspetta il prossimo slot di partenza e prenota quello successivo. */
    private void waitRateSlot() throws InterruptedException {
        // orario attuale in nanosecondi (orologio monotono, non risente dei cambi d'ora)
        long now = System.nanoTime();
        // se lo slot non è ancora arrivato, dormo fino a quel momento
        if (now < nextSlotNanos) {
            TimeUnit.NANOSECONDS.sleep(nextSlotNanos - now);
        }
        // prenoto il prossimo slot: parto dal più tardi tra "adesso" e "slot precedente", poi aggiungo la distanza minima
        nextSlotNanos = Math.max(now, nextSlotNanos) + minIntervalNanos;
    }

    /** Restituisce un posto alle richieste in volo, oppure lo elimina se il limite è stato abbassato. */
    private void releaseSlot() {
        synchronized (permitLock) {
            // se c'è una riduzione in sospeso, questo posto sparisce invece di tornare libero
            if (permitsToRetire > 0) {
                permitsToRetire--;
                return;
            }
            // altrimenti il posto torna disponibile per la prossima richiesta
            concurrency.release();
        }
    }

    // ================= COSTRUZIONE E ESITO =================

    /** Trasforma la descrizione della richiesta (ApiRequest) in un HttpRequest pronto per l'invio. */
    private HttpRequest buildHttpRequest(ApiRequest req, String jwt) {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                // URL completo: indirizzo del server + percorso + parametri già codificati
                .uri(URI.create(NetworkManager.getInstance().GetBaseURL() + req.path() + req.queryString()))
                // timeout di rete: parte solo all'invio, il tempo in coda non è incluso
                .timeout(Duration.ofMillis(NetworkManager.getInstance().getTimeout()))
                // dico al server che accetto risposte JSON
                .header("Accept", "application/json")
                // identifica questo client nei log del server
                .header("User-Agent", "GestioLan D-Client");

        // il JWT va solo sulle richieste che lo richiedono (es. non sul login)
        if (jwt != null) {
            b.header("Authorization", "Bearer " + jwt);
        }
        // Content-Type serve solo se sto inviando un body JSON
        if (req.body() != null) {
            b.header("Content-Type", "application/json");
        }

        // corpo della richiesta: vuoto per le GET, il JSON per POST/PUT
        HttpRequest.BodyPublisher publisher = req.body() == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(req.body());

        // imposta il metodo HTTP e il body, poi costruisce l'oggetto finale
        return b.method(req.method(), publisher).build();
    }

    /** Traduce la risposta del server in un ApiResult tipizzato. */
    private ApiResult fromResponse(HttpResponse<String> response, String jwtUsed) {
        int code = response.statusCode();
        // 401: token scaduto o non valido
        if (code == 401) {
            blockAuth(jwtUsed);
            return new ApiResult(Status.UNAUTHORIZED, code, response.body());
        }
        // 2xx: successo
        if (code >= 200 && code < 300) {
            return new ApiResult(Status.OK, code, response.body());
        }
        // qualunque altro codice (404, 500, ...): errore HTTP generico
        return new ApiResult(Status.HTTP_ERROR, code, response.body());
    }

    /** Gestisce un 401: blocca le richieste con login, ma solo se il token che l'ha causato è ancora quello attivo. */
    private void blockAuth(String jwtUsed) {
        // le richieste senza JWT non possono causare un blocco di sessione
        if (jwtUsed == null) return;

        SessionManager session = SessionManager.getInstance();
        // il 401 riguarda la sessione attuale solo se il JWT è ancora lo stesso
        boolean sameSession = session.isUserLogged() && jwtUsed.equals(session.getJWT());
        // se l'utente ha già rifatto il login, questo 401 si riferisce a un token vecchio: lo ignoro
        if (!sameSession) return;

        // compareAndSet: solo il primo 401 esegue il blocco, anche se ne arrivano più di uno insieme
        if (authBlocked.compareAndSet(false, true)) {
            // svuoto la sessione: il token non è più valido
            session.ClearSession();
            // TODO: notificare chi ascolta "login.UNAUTHORIZED" (sessione scaduta), una sola volta
        }
    }

    /** Traduce un errore di rete in un ApiResult. */
    private static ApiResult fromError(Throwable ex) {
        // CompletableFuture avvolge spesso l'eccezione in una CompletionException: leggo la causa vera
        Throwable cause = (ex instanceof CompletionException && ex.getCause() != null) ? ex.getCause() : ex;

        Status status;
        if (cause instanceof HttpTimeoutException || cause instanceof TimeoutException) {
            status = Status.TIMEOUT;                                  // nessuna risposta entro il tempo
        } else if (cause instanceof SSLHandshakeException) {
            status = Status.SSL_UNTRUSTED;                            // certificato non fidato: va prima di SSLException
        } else if (cause instanceof SSLException) {
            status = Status.SSL_ERROR;                                // altro problema TLS
        } else if (cause instanceof ConnectException || cause instanceof UnknownHostException) {
            status = Status.UNREACHABLE;                              // server non raggiungibile
        } else {
            status = Status.NETWORK_ERROR;                            // altro errore di rete
        }

        System.err.println("RequestDispatcher: errore di rete: " + cause);
        return ApiResult.of(status);
    }

    /** Una richiesta in coda o in volo. Il future è la "ricevuta" che il chiamante aspetta. */
    private static final class Pending {
        /** La descrizione di cosa inviare. */
        final ApiRequest request;
        /** Numero d'ordine di arrivo, usato per ordinare a parità di priorità. */
        final long seq;
        /** Si completa con l'esito della richiesta, oppure con CANCELLED se viene annullata. */
        final CompletableFuture<ApiResult> future = new CompletableFuture<>();

        Pending(ApiRequest request, long seq) {
            this.request = request;
            this.seq = seq;
        }
    }
}