# Sistema di comunicazione con il server

**Versione 2.** Il target è desktop JavaFX (Java 17). Il supporto Android (minSdk 26, Java 8) è ancora da fare.

## 1. Scopo

Tutte le chiamate HTTP verso il server passano da un unico componente, `RequestDispatcher`. Il sistema:

- centralizza JWT, timeout, errori, 401 e rate limiting;
- limita le partenze al secondo e le richieste in volo;
- annulla richieste obsolete (es. una ricerca sostituita da un'altra);
- dà priorità alle richieste importanti (es. login);
- restituisce a ogni chiamante un esito tipizzato (`ApiResult`), che il controller traduce in messaggi per la UI;
- si mantiene attivo anche se una singola richiesta o il thread di dispatch incontra un errore.

## 2. Flusso generale

```
ItemNetController            costruisce una ApiRequest ("cosa" chiedere)
        │
        ▼
RequestDispatcher.submit()   crea un Pending (richiesta + CompletableFuture) e lo accoda
        │
        ▼
PriorityBlockingQueue        ordine: priorità, poi arrivo
        │
        ▼
Thread "RequestDispatcher"   ciclo esterno (supervisore) → ciclo interno
        │  1. prende la richiesta più prioritaria (inHand)
        │  2. controlla annullamento, blocco 401, login
        │  3. prende un posto (max richieste in volo)
        │  4. aspetta il proprio slot (max partenze al secondo)
        │  5. costruisce l'HttpRequest con il JWT letto in quel momento
        ▼
HttpClient.sendAsync()       non blocca il thread di dispatch
        │  watchdog orTimeout: fallisce il future se la risposta non arriva in tempo
        │  alla risposta: rilascia il posto, traduce in ApiResult, completa il future
        ▼
ItemNetController            thenAccept → uiExecutor → handleItemsResult → Notify
        ▼
UI (ItemCardManager)
```

## 3. Componenti

| Classe | Package | Ruolo | Non fa |
|---|---|---|---|
| `NetworkManager` | `network.managers` | Configurazione: IP, porta, timeout, HTTP/HTTPS. Fornisce `GetBaseURL()`. | Non invia richieste. |
| `SessionManager` | `network.managers` | Sessione utente: username, email, JWT, `isUserLogged()`, `ClearSession()`. | Non conosce HTTP. |
| `ApiRequest` | `network.managers` | Descrizione immutabile di una richiesta. | Non costruisce `HttpRequest`, non invia. |
| `ApiResult` | `network.managers` | Esito tipizzato: stato, codice HTTP, body. | Non contiene messaggi UI. |
| `RequestDispatcher` | `network.managers` | Coda, supervisore, rate limiting, concorrenza, cancellazione, blocco 401, invio. Singleton. | Non conosce chiavi UI né modelli come `Item`. |
| `ItemNetController` | `network.item` | Costruisce richieste per gli item, traduce gli esiti, notifica la UI. | Non gestisce HTTP né JWT. |

## 4. Dettaglio dei componenti

### 4.1 NetworkManager (esistente)

Legge `server.ip` e `server.port` dal file di configurazione. Se il file manca usa `localhost` senza porta. `GetBaseURL()` restituisce ad esempio `http://192.168.1.10:8080`. `timeout` vale 2000 ms. Il timeout copre solo la rete, non il tempo passato in coda.

### 4.2 SessionManager

Singleton con `current_user`, dichiarato `volatile` perché viene letto dal thread di dispatch e scritto dal thread di rete.

- `getJWT()`, `getUsername()`, `getEmail()` restituiscono `null` se non c'è un utente loggato, invece di lanciare `NullPointerException`.
- `isUserLogged()` è vero se `current_user != null`.
- `ClearSession()` azzera l'utente.

Gli altri metodi (setter, `Update`) non sono stati ancora verificati per la stessa sicurezza.

### 4.3 ApiRequest

Descrive la richiesta senza costruirla. Si crea con il builder:

```java
ApiRequest.get("/api/Items/GetItems")
    .param("name", "martello")        // null o vuoto vengono ignorati
    .param("quantity", 2)
    .priority(ApiRequest.Priority.HIGH)   // NORMAL di default
    .group("items.search")            // per cancelGroup
    .noAuth()                         // solo per il login: non invia il JWT
    .build();
```

- **Immutabile** dopo `build()`.
- **Ordine dei parametri preservato** (`LinkedHashMap`).
- **Parametri codificati** con `URLEncoder` in UTF-8.
- **Priorità**: `HIGH`, `NORMAL`, `LOW`. Esce prima chi ha il valore più basso.
- **Auth**: di default serve il JWT. `noAuth()` lo disattiva.

### 4.4 ApiResult

Record con tre campi: `status`, `httpStatus` (0 se non c'è stata risposta), `body` (null se non c'è).

| Status | Quando |
|---|---|
| `OK` | risposta 2xx |
| `HTTP_ERROR` | altra risposta del server (404, 500, ...) |
| `UNAUTHORIZED` | 401, oppure richiesta che parte con l'auth bloccata |
| `NOT_LOGGED_IN` | richiesta che serve login, utente non loggato: non inviata |
| `TIMEOUT` | nessuna risposta entro il timeout, oppure watchdog scaduto |
| `UNREACHABLE` | server non raggiungibile (IP sbagliato, server spento) |
| `NETWORK_ERROR` | altro errore di rete, URL non valida, errore interno del dispatcher |
| `CANCELLED` | annullata da `cancelGroup` |

### 4.5 RequestDispatcher

**Campi principali**

- `queue`: `PriorityBlockingQueue<Pending>`, ordinata per priorità e poi per `seq`.
- `alive`: richieste non ancora concluse, usate da `cancelGroup`.
- `concurrency`: `Semaphore` con i posti per le richieste in volo. Non viene mai sostituito.
- `permitsToRetire`: posti da eliminare quando si liberano, dopo una riduzione di `maxConcurrent`.
- `maxPerSecond` / `minIntervalNanos`: limite di partenze. `volatile`.
- `authBlocked`: `AtomicBoolean`, true dopo un 401.
- `inHand`: richiesta in lavorazione, solo per il thread di dispatch.

**Thread e supervisore.** Un thread daemon esegue `dispatchLoop()`. Il ciclo esterno riavvia il ciclo interno se si rompe per un `Error` o un'eccezione imprevista. Se la richiesta in lavorazione è ancora aperta, viene completata con `NETWORK_ERROR`. Una pausa di 100 ms evita riavvii a raffica. Una `InterruptedException` ferma il thread senza riavvio.

**Gestione di una richiesta (`dispatchOne`)**

1. Se il future è già concluso (annullato), esce.
2. Se la richiesta richiede auth: se `authBlocked` è attivo, completa con `UNAUTHORIZED`; legge il JWT una sola volta; se è null completa con `NOT_LOGGED_IN`.
3. Prende un posto (`concurrency.acquire()`).
4. Aspetta il proprio slot (`waitRateSlot`).
5. Se nel frattempo è stata annullata, esce. Il `finally` restituisce il posto.
6. Chiama `send`. Da quel momento il posto lo rilascia la risposta HTTP.

Il `finally` restituisce il posto ogni volta che la richiesta non parte, anche con un `Error`.

**Invio (`send`).** Costruisce l'`HttpRequest` con il JWT ricevuto dal chiamante. Chiama `sendAsync` con un watchdog `orTimeout(timeout + 2 s)`. Quando la risposta arriva, o il watchdog scatta, rilascia il posto e completa il future. Se la traduzione della risposta lancia un'eccezione, il future viene comunque completato con `NETWORK_ERROR`.

**Traduzione degli esiti.**
- `fromResponse`: 401 → `UNAUTHORIZED` e blocco; 2xx → `OK`; altro → `HTTP_ERROR`.
- `fromError`: `HttpTimeoutException` o `TimeoutException` → `TIMEOUT`; `ConnectException` o `UnknownHostException` → `UNREACHABLE`; altro → `NETWORK_ERROR`.

**Limite di partenze (`maxPerSecond`, default 50).** Intervallo minimo `1s / maxPerSecond`, calcolato con `nextSlotNanos`. Usato solo dal thread di dispatch.

**Limite in volo (`maxConcurrent`, default 8).** Un `Semaphore`. Il posto si libera quando il server risponde o quando c'è un errore.

**Setter.**
- `setMaxPerSecond(n)`: vale dalla prossima partenza. Accetta solo `n >= 1`.
- `setMaxConcurrent(n)`: se aumenta, i posti sono subito disponibili. Se diminuisce, i posti liberi vengono tolti subito e quelli occupati vengono eliminati man mano che si liberano. Nessuna richiesta viene annullata. Accetta solo `n >= 1`.

**Cancellazione (`cancelGroup`).** Completa con `CANCELLED` tutte le richieste dei gruppi indicati, in coda o in volo. Restituisce il numero di richieste annullate. Le richieste in volo mantengono il posto fino alla risposta del server, per scelta.

**Blocco 401.** In `blockAuth`, il primo 401 che riguarda la sessione attuale (il JWT usato è ancora quello attivo) imposta `authBlocked` e svuota la sessione. Un 401 su un token vecchio viene ignorato. `unblockAuth()` va chiamato dopo un login riuscito.

### 4.6 ItemNetController

Estende `Subject`. Non conosce `Platform` né JavaFX.

- `uiExecutor`: nessun default. Il desktop lo imposta con `setUiExecutor(Platform::runLater)` all'avvio. Se manca, `requireUiExecutor()` lancia `IllegalStateException`, così l'errore compare subito.
- `fetchItems(...)`: costruisce la richiesta `GET /api/Items/GetItems` con i filtri, annulla i gruppi `items.search` e `items.byId`, invia. Il callback passa per `uiExecutor`.
- `fetchItemsByIds(List<Integer>)`: una richiesta per ID distinto, inviate con `submitAll`. Notifica una sola volta: con la lista degli item trovati, oppure con `items.CANNOT_FETCH`. Se una richiesta è stata annullata, non notifica nulla.
- `handleItemsResult(ApiResult)`: traduce lo stato in `Notify` o in parsing della lista.

## 5. Regole di funzionamento

- **Ordine dei risultati.** `submitAll` restituisce i risultati nello stesso ordine delle richieste. `results.get(i)` corrisponde a `ids.get(i)`.
- **Thread.** Il thread di dispatch e le callback di `HttpClient` non sono il thread UI. Ogni aggiornamento della UI passa da `uiExecutor`.
- **Thread safety.** `maxPerSecond` e `minIntervalNanos` sono `volatile`. `maxConcurrent` e `permitsToRetire` sono protetti da `permitLock`. `inHand` e `nextSlotNanos` sono usati solo dal thread di dispatch.
- **Nessun retry.** Non è implementato. Previsto solo per le GET, in futuro.
- **Starvation.** Con molte richieste `HIGH`, le `LOW` possono attendere a lungo. Non c'è ancora un meccanismo di invecchiamento.

## 6. Dove inserire le notifiche

| # | Punto | Evento | Stato |
|---|---|---|---|
| 1 | `RequestDispatcher.cancelGroup`, TODO | "N richieste abortite" | Da fare. Il numero è già in `count`. |
| 2 | `RequestDispatcher.blockAuth`, TODO | "Sessione scaduta", una sola volta | Da fare. È il punto giusto per l'evento unico (problema A). |
| 3 | `ItemNetController.handleItemsResult` | `login.UNAUTHORIZED`, `login.NOT_LOGGED_IN`, `login.SERVER_TIMEOUT`, `login.SERVER_UNREACHABLE`, `items.CANNOT_FETCH` | Presente. Vedi problema A. |
| 4 | `ItemNetController.fetchItemsByIds` | `Notify(items)` o `items.CANNOT_FETCH` | Presente. |
| 5 | Supervisore, `dispatchLoop` | Errore interno del thread | Solo log. Notifica opzionale. |

## 7. Stato dei problemi

| Problema | Stato | Note |
|---|---|---|
| A. Popup 401 ripetuti | **Aperto** | Su `UNAUTHORIZED` ogni controller mostra un popup. Soluzione: il controller non notifica, e `blockAuth` emette un solo evento. |
| B. Thread di dispatch che muore | **Risolto** | Supervisore con riavvio sullo stesso thread. Da verificare con test. |
| C. Posto del semaforo perso | **Risolto** | Il `finally` in `dispatchOne` lo restituisce. |
| D. Richieste annullate in volo occupano un posto | Voluto | Il posto rappresenta il carico reale sul server. |
| E. Timeout senza tempo in coda | Voluto | Come deciso. |
| F. Nessun test automatico | **Aperto** | Vedi sezione 9. |
| G. SessionManager e null | **Parziale** | Getter sicuri. Setter e `Update` da verificare. |
| H. Body lento che trattiene un posto | **Mitigato** | Watchdog `orTimeout`. La connessione sottostante non viene interrotta. |
| I. `setUiExecutor` non chiamato | **Risolto** | Errore esplicito. |
| J. Android | **Aperto** | Vedi sezione 8. |

## 8. Compatibilità Android (minSdk 26, Java 8)

Da fare prima del mobile:

- `java.net.http` non esiste su Android. Il trasporto va astratto in un'interfaccia `HttpTransport`, con `JdkHttpTransport` su desktop e `OkHttpTransport` su Android.
- `ApiResult` è un `record`, che Java 8 non supporta. Va riscritto come classe normale.
- `orTimeout` è Java 9+. Su Android va sostituito con un watchdog con `ScheduledExecutorService`.
- `Stream.toList()`, `List.of`, `Map.copyOf` non sono disponibili su Java 8. Vanno sostituiti.
- `URLEncoder.encode(s, Charset)` su Android è disponibile solo da API 33. Si usa la versione con il nome del charset dentro un `try/catch`.
- Gli executor UI diventano `new Handler(Looper.getMainLooper())::post`.
- Con R8 in release, i modelli come `Item` vanno protetti con `@Keep` o regole ProGuard.

Verifica rapida: impostare `<maven.compiler.release>8</maven.compiler.release>` in `shared` e compilare. Il compilatore segnala le API non disponibili.

## 9. Test da scrivere

Con un trasporto finto (`HttpTransport` simulato):

1. `sendAsync` lancia un'eccezione: il posto torna libero e il future si completa.
2. Il future non si completa mai: il watchdog lo completa come `TIMEOUT`.
3. Un 401 seguito da richieste con e senza auth: le prime falliscono, le `noAuth()` passano.
4. 20 richieste con `maxConcurrent = 8`: in volo non ce ne sono mai più di 8.
5. `cancelGroup` mentre le richieste sono in volo: il numero restituito è corretto e i futuri si completano con `CANCELLED`.
6. Un'eccezione nel loop interno: il supervisore riavvia il ciclo e le richieste successive vengono gestite.

## 10. Come usare

```java
// All'avvio del desktop
ItemNetController.getInstance().setUiExecutor(Platform::runLater);

RequestDispatcher dispatcher = RequestDispatcher.getInstance();
dispatcher.setMaxPerSecond(20);
dispatcher.setMaxConcurrent(4);
dispatcher.unblockAuth();                       // dopo un login riuscito
int annullate = dispatcher.cancelGroup("items.search", "items.byId");
```

## 11. Come aggiungere un nuovo controller

1. Creare il controller, estendendo `Subject`, ad esempio `CategoryNetController`.
2. Definire i gruppi come costanti (es. `"categories.list"`).
3. Costruire le richieste con `ApiRequest.get(...)` o `ApiRequest.post(...)`, assegnando un gruppo.
4. Inviare con `RequestDispatcher.getInstance().submit(...)`.
5. Nel `thenAccept`, passare il lavoro a `uiExecutor` e tradurre l'`ApiResult` con `Notify`.
6. Per il login, usare `noAuth()` e chiamare `unblockAuth()` dopo il successo.

Il controller non crea mai `HttpRequest`, non gestisce `HttpClient` e non legge il JWT.

## 12. Prossimi passi

1. Applicare la soluzione al problema A (popup 401 unico).
2. Introdurre `HttpTransport` e scrivere i test della sezione 9.
3. Compilare e verificare su desktop.
4. Preparare il supporto Android.

Vuoi che parta dal punto 1 o dal punto 2?