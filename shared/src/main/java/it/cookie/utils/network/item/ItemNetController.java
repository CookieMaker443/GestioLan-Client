package it.cookie.utils.network.item;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import it.cookie.utils.interfaces.observer.Subject;
import it.cookie.utils.network.managers.ApiRequest;
import it.cookie.utils.network.managers.ApiResult;
import it.cookie.utils.network.managers.RequestDispatcher;

// estende subject, cosi poi notifica il respondabile che gestisce i dati
// es: ItemCardManager per Desktop, ItemCardManager per Mobile
public class ItemNetController extends Subject {

    // Parser JSON: trasforma il testo della risposta in oggetti Item
    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    // Nomi dei gruppi: cancelGroup usa questi nomi per annullare le richieste correlate
    private static final String ITEMS_SEARCH = "items.search";
    private static final String ITEMS_BY_ID  = "items.byId";

    // Dove eseguire il codice che aggiorna la UI.
    // Di default: lo esegue subito nel thread corrente (utile per i test, non per la UI).
    // Il desktop lo sostituisce con Platform::runLater tramite setUiExecutor.
    private Executor uiExecutor = command -> command.run();

    private static ItemNetController istance;

    public static synchronized ItemNetController getInstance() {
        if (istance == null) {
            istance = new ItemNetController();
        }
        return istance;
    }

    // Imposta il thread della UI. Va chiamato dal progetto desktop all'avvio.
    public void setUiExecutor(Executor uiExecutor) {
        // requireNonNull: se qualcuno passa null, l'errore esce subito e non più tardi
        this.uiExecutor = Objects.requireNonNull(uiExecutor);
    }

    public void fetchItems(
            String name,
            boolean useQtyFilter, boolean searchLessQty, int qtyValue,
            String selectedTypeQty,
            boolean useImageFilter, boolean hasImageOnly,
            boolean useCategoryFilter, boolean useCategory, int categoryId)
    {
        // Costruisce la richiesta: path, parametri e gruppo
        ApiRequest.Builder req = ApiRequest.get("/api/Items/GetItems")
                .param("name", name)          // param ignora i valori null o vuoti
                .group(ITEMS_SEARCH);         // la richiesta appartiene al gruppo della ricerca

        // Filtro quantità: aggiunto solo se l'utente lo ha attivato
        if (useQtyFilter) {
            req.param("quantity", qtyValue)
               .param("type_quantity", selectedTypeQty)
               .param("searchLess", searchLessQty);
        }
        // Filtro immagine: aggiunto solo se l'utente lo ha attivato
        if (useImageFilter) {
            req.param("has_image", hasImageOnly);
        }
        // Filtro categoria: has_category sempre, id_category solo se la categoria è scelta
        if (useCategoryFilter) {
            req.param("has_category", useCategory);
            if (useCategory) {
                req.param("id_category", categoryId);
            }
        }

        RequestDispatcher dispatcher = RequestDispatcher.getInstance();
        // Una nuova ricerca annulla le ricerche e i caricamenti per ID ancora in corso
        dispatcher.cancelGroup(ITEMS_SEARCH, ITEMS_BY_ID);

        // Invia la richiesta. Il callback arriva su un thread di rete,
        // quindi la gestione del risultato viene passata a uiExecutor
        dispatcher.submit(req.build())
                .thenAccept(result -> uiExecutor.execute(() -> handleItemsResult(result)));
    }

    public void fetchItemsByIds(List<Integer> ids) {
        // Una richiesta per ciascun ID diverso: distinct evita di chiedere due volte lo stesso
        List<ApiRequest> requests = ids.stream()
                .distinct()
                .map(id -> ApiRequest.get("/api/Items/GetItems/" + id).group(ITEMS_BY_ID).build())
                .toList();

        RequestDispatcher dispatcher = RequestDispatcher.getInstance();
        // Annulla la ricerca precedente, sia per nome sia per ID
        dispatcher.cancelGroup(ITEMS_SEARCH, ITEMS_BY_ID);

        // submitAll invia tutte le richieste e completa quando sono tutte finite.
        // I risultati sono nello stesso ordine degli ID.
        dispatcher.submitAll(requests)
                .thenAccept(results -> uiExecutor.execute(() -> {
                    // Se una richiesta è stata annullata, è partita una ricerca più recente: non mostro nulla
                    if (results.stream().anyMatch(r -> r.status() == ApiResult.Status.CANCELLED)) {
                        return;
                    }

                    // Tengo solo le risposte OK, poi trasformo il body in Item e scarto i parsing falliti
                    List<Item> items = results.stream()
                            .filter(ApiResult::isOk)
                            .map(r -> readItem(r.body()))
                            .filter(Objects::nonNull)
                            .toList();

                    // Notifico una sola volta: con la lista, oppure con l'errore se non c'è nulla
                    if (items.isEmpty()) {
                        Notify("items.CANNOT_FETCH");
                    } else {
                        Notify(items);
                    }
                }));
    }

    // Traduce l'esito della richiesta in un messaggio per la UI (o in una lista di item)
    private void handleItemsResult(ApiResult result) {
        switch (result.status()) {
            case OK            -> handleSuccessfulResponse(result.body());
            case CANCELLED     -> { /* ignorata: c'è una ricerca più recente */ }
            case UNAUTHORIZED  -> Notify("login.UNAUTHORIZED");
            case NOT_LOGGED_IN -> Notify("login.NOT_LOGGED_IN");
            case TIMEOUT       -> Notify("login.SERVER_TIMEOUT");
            case UNREACHABLE   -> Notify("login.SERVER_UNREACHABLE");
            default            -> Notify("items.CANNOT_FETCH");
        }
    }

    // Converte il JSON di un singolo item in un oggetto Item. Restituisce null se fallisce.
    private Item readItem(String body) {
        try {
            return objectMapper.readValue(body, Item.class);
        } catch (Exception e) {
            System.err.println("Errore parsing item: " + e.getMessage());
            return null;
        }
    }

    // Converte il JSON di una lista di item (risposta della ricerca) e notifica chi ascolta
    private void handleSuccessfulResponse(String responseBody) {
        try {
            // Deserializza il JSON in una lista di Item
            List<Item> items = objectMapper.readValue(
                responseBody,
                objectMapper.getTypeFactory().constructCollectionType(List.class, Item.class)
            );
            Notify(items); // manda la lista a chi ascolta
        } catch (Exception e) {
            System.err.println("Errore parsing items: " + e.getMessage());
            Notify("items.PARSING_ERROR");
        }
    }
}