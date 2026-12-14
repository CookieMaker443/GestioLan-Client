package it.cookie.utils.network.item;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import it.cookie.utils.interfaces.observer.Subject;
import it.cookie.utils.network.managers.NetworkManager;
import it.cookie.utils.network.managers.SessionManager;

// estende subject, cosi poi notifica il respondabile che gestisce i dati
// es: ItemCardManager per Desktop, ItemCardManager per Mobile
public class ItemNetController extends Subject {
    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    private static ItemNetController istance;

    public static synchronized ItemNetController getInstance() {
        if(istance == null) {
            istance = new ItemNetController();
        }
        return istance;
    }

    public void fetchItems(
        String name,
        boolean useQtyFilter, boolean searchLessQty, int qtyValue, 
        String selectedTypeQty, 
        boolean useImageFilter, boolean hasImageOnly, 
        boolean useCategoryFilter, boolean useCategory, int categoryId)
    {

        // senza login non c'è il JWT: notifico l'errore e non invio la richiesta
        if (!SessionManager.getInstance().isUserLogged()) {
            Notify("login.NOT_LOGGED_IN"); // il popup leggerà questa chiave
            return;
        }

        try{

            /* https://cookie.gestiolan.lan/api/Items/GetItems?
            name=string
            quantity=1
            type_quantity=item 
            has_image=true
            has_category=true
            id_category=2
            */

            // costruisce la richiesta
            // costruisce la query dell'url in base ai parametri passati
            // endpoint per la ricerca per nome, con il nome codificato per l'URL
            StringBuilder urlBuilder = new StringBuilder(NetworkManager.getInstance().GetBaseURL() + "/api/Items/GetItems?");
            if(name != null && !name.isEmpty()) {
                urlBuilder.append("name=")
                .append(URLEncoder.encode(name, StandardCharsets.UTF_8))
                .append("&");
            }

            if (useQtyFilter) {
                urlBuilder.append("quantity=")
                .append(qtyValue)
                .append("&type_quantity=")
                .append(selectedTypeQty)
                .append("&searchLess=")
                .append(searchLessQty)
                .append("&");
            }
            
            if(useImageFilter) {
                if (hasImageOnly) {
                    urlBuilder.append("has_image=true&");
                } else {
                    urlBuilder.append("has_image=false&");  
                }
            }

            if(useCategoryFilter){
                if (useCategory) {
                    urlBuilder.append("has_category=true&")
                    .append("id_category=")
                    .append(categoryId)
                    .append("&");
                } else {
                    urlBuilder.append("has_category=false&");
                }
            }
            

            urlBuilder.setLength(urlBuilder.length() - 1); // Rimuove l'ultimo '&' o '?' se presente

            System.out.println("ItemNetController: URL richiesta items: " + urlBuilder.toString());
            System.out.println("ItemNetController: JWT: " + SessionManager.getInstance().getJWT());
            System.out.println("ItemNetController: User: " + SessionManager.getInstance().getUsername());
            System.out.println("ItemNetController: Mail: " + SessionManager.getInstance().getEmail());
            System.out.println("ItemNetController: isLogged: " + SessionManager.getInstance().isUserLogged());

            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(urlBuilder.toString()))
                .timeout(java.time.Duration.ofMillis(NetworkManager.getInstance().getTimeout()))
                .header("Authorization", "Bearer " + SessionManager.getInstance().getJWT())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("User-Agent", "GestioLan D-Client")
                .GET()
                .build();

            // Invia la richiesta e ottieni la risposta
            httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenAccept(response -> {
                    if (response.statusCode() == 200) {
                        handleSuccessfulResponse(response.body());
                    } else if (response.statusCode() == 401) {
                        SessionManager.getInstance().ClearSession(); // token scaduto o non valido: la sessione non è più valida
                        Notify("login.UNAUTHORIZED");
                    } else {
                        System.err.println("Errore Risposta Items: " + response.statusCode() + " - " + response.body());
                        String errorMessage = "items.CANNOT_FETCH"; // Default
                        Notify(errorMessage);
                        // creare un popup con il messaggio di errore dal server
                    }
                }).exceptionally(ex -> {
                    
                    // Verrà stampato qui se l'IP è sbagliato o il timer scade
                    System.err.println("--- ERRORE ITEMS ---");
                    System.err.println("Causa: " + ex.getCause()); 
                    System.err.println("Messaggio: " + ex.getMessage());
            
                    Throwable cause = ex.getCause();
                    String errorKey = "items.CANNOT_FETCH"; // Default

                    if (cause instanceof java.net.http.HttpConnectTimeoutException) {
                        errorKey = "login.SERVER_TIMEOUT";
                    } else if (cause instanceof java.net.ConnectException) {
                        errorKey = "login.SERVER_UNREACHABLE";
                    } else if (cause instanceof java.net.UnknownHostException) {
                        errorKey = "login.SERVER_UNREACHABLE";
                    }

                    System.err.println("Errore rilevato: " + errorKey);
    
                    
                    Notify(errorKey); // <--- PASSIAMO LA STRINGA, NON NULL
                    return null;
            });
        } catch (Exception e) {
            e.printStackTrace();
            Notify("items.CANNOT_FETCH");
        }
    }

    // Cerca uno o più item per ID: una richiesta per ciascun ID, poi notifica una sola volta con tutti i risultati
    public void fetchItemsByIds(List<Integer> ids) {

        // senza login non c'è il JWT: notifico l'errore e non invio la richiesta
        if (!SessionManager.getInstance().isUserLogged()) {
            Notify("login.NOT_LOGGED_IN"); // il popup leggerà questa chiave
            return;
        }

        // distinct: lo stesso ID non viene richiesto due volte
        List<CompletableFuture<Item>> requests = ids.stream()
            .distinct()
            .map(this::requestItemById)
            .toList();

        CompletableFuture.allOf(requests.toArray(new CompletableFuture[0]))
            .thenRun(() -> {
                List<Item> items = requests.stream()
                    .map(CompletableFuture::join) // join non lancia eccezioni: requestItemById gestisce gli errori
                    .filter(Objects::nonNull)
                    .toList();

                if (items.isEmpty()) {
                    Notify("items.CANNOT_FETCH"); // nessun ID trovato o errore di rete
                } else {
                    Notify(items);
                }
            });
    }

    // Richiesta per un singolo ID: se fallisce restituisce null invece di propagare l'errore
    private CompletableFuture<Item> requestItemById(int id) {
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(NetworkManager.getInstance().GetBaseURL() + "/api/Items/GetItems/" + id))
            .timeout(java.time.Duration.ofMillis(NetworkManager.getInstance().getTimeout()))
            .header("Authorization", "Bearer " + SessionManager.getInstance().getJWT())
            .header("Accept", "application/json")
            .header("User-Agent", "GestioLan D-Client")
            .GET()
            .build();

        return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
            .thenApply(response -> {
                if (response.statusCode() != 200) {
                    System.err.println("Errore item " + id + ": " + response.statusCode());
                    return null;
                }
                try {
                    return objectMapper.readValue(response.body(), Item.class);
                } catch (Exception e) {
                    System.err.println("Errore parsing item " + id + ": " + e.getMessage());
                    return null;
                }
            })
            .exceptionally(ex -> {
                System.err.println("Errore rete item " + id + ": " + ex.getMessage());
                return null;
            });
    }

    private void handleSuccessfulResponse(String responseBody){
        try {
            // Deserializza il JSON in una lista di Item
            List<Item> items = objectMapper.readValue(
                responseBody,
                objectMapper.getTypeFactory().constructCollectionType(List.class, Item.class)
            );
            Notify(items); // <-- manda la lista a chi ascolta
        } catch (Exception e) {
            System.err.println("Errore parsing items: " + e.getMessage());
            Notify("items.PARSING_ERROR");
        }
    }
}
