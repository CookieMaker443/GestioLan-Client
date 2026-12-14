package it.cookie.progetti.controllers.Dashboard;

import java.util.ArrayList;
import java.util.List;

import it.cookie.progetti.managers.ItemCardManager;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

public class DashboardController {
    
    @FXML private StackPane root;                     // nodo base

    @FXML private VBox sidebar;                       // Contenitore del logo e delle  categorie


    // Variabili per la gestione della sezione delle categorie
    @FXML private ScrollPane categoryScroll;          // contenitore del VBox categoryList per scrollare le righe

    @FXML private VBox categoryList;                  // Contenitore per le righe delle categorie

    @FXML private Button newCategoryButton;

    @FXML private Button deleteCategoriesButton;


    // Variabili per la gestione della sezione principale della dashboard
    @FXML private VBox mainArea;                      // Contenitore per la sezione principale della dashboard (barra di ricerca, filtri, visualizzazione item, ecc.)

    @FXML private VBox topSection;                    // Contenitore per la barra di ricerca e i filtri

    @FXML private Button avatarButton;                // Bottone per aprire il menu del profilo


    // Variabili per la gestione della ricerca e dei filtri
    @FXML private TextField searchField;              // barra di ricerca

    @FXML private ToggleButton searchByNameToggle;    // ricerca per nome

    @FXML private ToggleGroup searchModeGroup;

    @FXML private ToggleButton searchByIdToggle;      // ricerca per ID


    // Filtri di quantita
    @FXML private CheckBox quantityFilterCheck;       // checkbox per abilitare/disabilitare il filtro di quantità

    @FXML private TextField quantityField;            // filtro di quantità (in interi)

    @FXML private ComboBox<String> compareCombo;              // filtro di maggiore o minore

    @FXML private ComboBox<String> unitTypeCombo;             // filtro di tipo di unità (es. kg, l, item, ecc.)


    // Variabili sui filtri di categotrie e immagini
    @FXML private ToggleButton imagesAllToggle;

    @FXML private ToggleGroup imageFilterGroup;

    @FXML private ToggleButton imagesWithToggle;

    @FXML private ToggleButton imagesWithoutToggle;

    @FXML private ToggleButton categoriesAllToggle;

    @FXML private ToggleGroup categoryFilterGroup;

    @FXML private ToggleButton categoriesWithToggle;

    @FXML private ToggleButton categoriesWithoutToggle;


    // Variabili dei 4 tasti principali della dashboard
    @FXML private Button resetButton;

    @FXML private Button searchButton;

    @FXML private Button addButton;

    @FXML private Button deleteButton;

    @FXML private Label selectionHintLabel;


    // Variabili per la gestione della visualizzazione degli item
    @FXML private ScrollPane itemScroll;

    @FXML private Label noItemsLabel;

    @FXML private FlowPane itemGrid;

    /*
    @FXML private VBox ItemCard; // Da aggiungere
    */

    // Variabili per la gestione della paginazione
    @FXML private HBox paginationBar;

    @FXML private Label rangeLabel;

    @FXML private Button firstPageButton;

    @FXML private Button prevPageButton;

    @FXML private Label pageLabel;

    @FXML private Button nextPageButton;

    @FXML private Button lastPageButton;


    // Riferimetni per oggetti esterni
    @FXML private ChatPanelController chatPanelController;
    @FXML private ProfileMenuController profileMenuController;
    
    @FXML private VBox chatPanel;         // Contenitore per il pannello della chat (es. lista conversazioni, messaggi)

    @FXML private VBox profileMenu;       // Contenitore per il menu del profilo (es. impostazioni, logout)

    @FXML private Button chatFab;         // Floating Action Button per aprire/chiudere il pannello della chat

    
    // ----- Setup iniziale
    @FXML
    private void initialize() {
        // Hint: initialize() will be called when the associated FXML has been completely loaded.
        // accetta solo cifre (massimo 9) nel campo quantità
        quantityField.setTextFormatter(new TextFormatter<>(change ->
        change.getControlNewText().matches("\\d{0,9}") ? change : null));
        
        // Imposta la visibilità dei pannelli esterni (chat e menu profilo) in base alla loro proprietà "visible"
        chatPanel.managedProperty().bind(chatPanel.visibleProperty());
        profileMenu.managedProperty().bind(profileMenu.visibleProperty());

        // Imposta la callback per la chiusura del pannello chat
        chatPanelController.setOnCloseRequested(this::onOpenChat);

        // dice a ItemCardManager dove mettere le varie card
        ItemCardManager.getInstance().setContainer(itemGrid);
        //carica le categorie
    }

    // ====== Sidebar categorie ======
    @FXML private void onNewCategory() { 
        // Controlla se sei un admin prima di aprire il popup per la creazione di una nuova categoria
    }
    @FXML private void onDeleteCategories() { }

    // ====== Testata / ricerca / filtri ======
    @FXML private void onToggleProfileMenu() { profileMenu.setVisible(!profileMenu.isVisible()); }


    @FXML private void onSearch() { 
        startSearch();
    }

    private boolean isSearchingByID(){ return (searchByIdToggle.isSelected()); }

    private void startSearch() {
        if (isSearchingByID()) {
        // più ID separati da virgola (es. "3,2,54"): una richiesta per ciascuno
        List<Integer> ids = new ArrayList<>();
        for (String part : searchField.getText().split(",")) {
            String trimmed = part.trim();
            try {
                ids.add(Integer.parseInt(trimmed));
            } catch (NumberFormatException e) {
                // parte vuota o non numerica: la salto
                System.err.println("ID non valido: '" + trimmed + "'");
            }
        }
        if (!ids.isEmpty()) {
            ItemCardManager.getInstance().loadItemsByIds(ids);
        }
        return;
    }

        // ricerca per nome: endpoint GetItems con i filtri
        String name = searchField.getText();

        // check if quantity filter is used
        boolean useQtyFilter = checkIfUseQtyFilter();
        boolean searchLessQty = setQtySearchFilter();
        int qtyValue = getQtyValue();
        String selectedTypeQty = unitTypeCombo.getValue();
        if (selectedTypeQty == null) { // senza unità di misura il filtro quantità non ha senso
            useQtyFilter = false;
        }

        // check if image filter is used
        boolean useImageFilter = checkIfUseImageFilter();
        boolean imageFilter = setImageFilter();

        // check if category is set, and if true, calc the IDs
        boolean useCategoryFilter = checkIfUseCategoryFilter();
        boolean categoryFilter = setCategoryFilter();
        int categoryId = getCategoriesToSearch();
        if (categoryFilter && categoryId == 0) { // "con categoria" ma nessuna scelta: non filtrare
            useCategoryFilter = false;
        }

        ItemCardManager.getInstance().loadItems(name, 
            useQtyFilter, searchLessQty, qtyValue, selectedTypeQty, 
            useImageFilter, imageFilter,
            useCategoryFilter, categoryFilter, categoryId);
    }

    private boolean checkIfUseQtyFilter(){ return (quantityFilterCheck.isSelected()); }

    private boolean setQtySearchFilter() {
        // cerca item con quantità minore?
        // true : < | false : >
        return ("<".equals(compareCombo.getValue()));
    }

    private boolean checkIfUseImageFilter(){ return (!imagesAllToggle.isSelected()); }

    private boolean setImageFilter() {
        // se true, trova solo item con  immagini
        // se false, trova item senza immagini
        return (imagesWithToggle.isSelected());
    }

    private boolean checkIfUseCategoryFilter(){ return (!categoriesAllToggle.isSelected()); }

    private boolean setCategoryFilter() {
        // se true, trova solo item con categorie (quelle selezionate)
        // se false, trova item senza categorie
        return (categoriesWithToggle.isSelected());
    }

    private int getCategoriesToSearch(){
        // ogni categoria è una potenza di 2 (1, 2, 4, 8...), quindi le unisco con OR bit a bit
        int mask = 0;
        for (Node row : categoryList.getChildren()) {
            if (row instanceof CheckBox cb && cb.isSelected()) {
                mask |= (Integer) cb.getUserData();
            }
        }
        return mask;
    }

    private int getQtyValue(){
        String text = quantityField.getText();

        // campo vuoto: uso 0 come valore di default
        if (text == null || text.isEmpty()) {
            return 0;
        }

        // il TextFormatter garantisce che ci siano solo cifre, ma parseInt può comunque fallire (es. numeri troppo grandi)
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @FXML private void onReset() { 
        // Filtri immagini e categorie -> "tutti gli articoli"
        imagesAllToggle.setSelected(true);
        imagesWithoutToggle.setSelected(false);
        imagesWithToggle.setSelected(false);

        categoriesAllToggle.setSelected(true);
        categoriesWithoutToggle.setSelected(false);
        categoriesWithToggle.setSelected(false);

        // Filtro quantità: checkbox spenta, quantità a 0, confronto e tipo senza valore
        quantityFilterCheck.setSelected(false);
        quantityField.setText("0");
        compareCombo.getSelectionModel().clearSelection();
        unitTypeCombo.getSelectionModel().clearSelection();

        // Barra di ricerca pulita
        searchField.clear();

        // TODO: deselezionare le categorie scelte nella sidebar

        // TODO: rilanciare la ricerca con i filtri azzerati (es. onSearch() / reload pagina 1)

    }  

    

    @FXML private void onAddOrConfirmDelete() { }
    @FXML private void onDeleteOrCancel() { }

    // ====== Paginazione ======
    @FXML private void onFirstPage() { }
    @FXML private void onPrevPage() { }
    @FXML private void onNextPage() { }
    @FXML private void onLastPage() { }

    // ====== Chat ======
    @FXML private void onOpenChat() { 
        setChatOpen(!chatPanel.isVisible());
    }

    private void setChatOpen(boolean open) {
        //se la chat è chiusa e il pannello delle impostazioni è aperto, chiudi il pannello delle impostazioni
        if (open && profileMenu.isVisible()) {
            profileMenu.setVisible(false);
        }

        // imposta la visibilità del pannello della chat e sposta il FAB di conseguenza
        chatPanel.setVisible(open);

        // sposta il FAB di 400px a sinistra se la chat è aperta, altrimenti lo riporta a destra
        chatFab.setTranslateX(open ? -400 : 0);
    }

}
