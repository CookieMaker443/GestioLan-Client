package it.cookie.progetti.controllers.Dashboard.ItemCard;

import java.io.IOException;

import it.cookie.progetti.managers.SceneManager;
import it.cookie.progetti.managers.SceneManager.SceneKeys;
import it.cookie.utils.network.item.Item;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.image.ImageView;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

public class ItemCardPopupController {

    // i nomi devono essere uguali agli fx:id dell'FXML
    @FXML private StackPane root;                 // overlay intero, serve per chiudere il popup
    @FXML private VBox dialog;
    @FXML private Label itemNameLabel;
    @FXML private Button closeButton;

    @FXML private ImageView itemImage;
    @FXML private Label noImageLabel;
    @FXML private Button uploadImageButton;
    @FXML private Button removeImageButton;
    @FXML private Button refreshImageButton;
    @FXML private Button searchMetadataButton;

    @FXML private Button unitButton;
    @FXML private Node unitBadge;                 // incluso con fx:include
    @FXML private TextField quantityField;
    @FXML private VBox unitMenu;
    @FXML private FlowPane categoryChips;
    @FXML private Label itemIdLabel;

    @FXML private VBox titleBox;
    @FXML private TextField titleField;
    @FXML private TextArea descriptionArea;

    @FXML private Button deleteButton;
    @FXML private Button cancelEditButton;
    @FXML private Button editButton;
    @FXML private Button saveButton;

    private Item item;

    private static final double WIDTH_RATIO = 0.8;   // 80% della larghezza della dashboard
    private static final double HEIGHT_RATIO = 0.8;  // 80% dell'altezza della dashboard

    // valori salvati all'inizio della modifica, per poterli ripristinare con "Annulla modifiche"
    private String savedTitle;
    private String savedDescription;
    private String savedQuantity;

    @FXML
    private void initialize() {
        // solo cifre (massimo 9) nel campo quantità, come nella dashboard
        quantityField.setTextFormatter(new TextFormatter<>(change ->
            change.getControlNewText().matches("\\d{0,9}") ? change : null));

        // all'apertura il popup è in sola lettura
        setEditing(false);
    }

    // Apre il popup sopra la dashboard, nella stessa finestra. host è il nodo radice della dashboard (StackPane).
    public static void show(Item item, StackPane host) {
        try {
            FXMLLoader loader = SceneManager.getInstance().createLoader(SceneKeys.ITEM_CARD_POPUP);
            StackPane popup = loader.load();

            ItemCardPopupController controller = loader.getController();
            controller.setItem(item);
            controller.bindSize(host);

            host.getChildren().add(popup);
        } catch (IOException e) {
            System.err.println("Errore apertura dettaglio item: " + e.getMessage());
        }
    }

    // il dialog occupa una percentuale di host e resta centrato (lo StackPane centra i figli di default)
    private void bindSize(StackPane host) {
        dialog.prefWidthProperty().bind(host.widthProperty().multiply(WIDTH_RATIO));
        dialog.maxWidthProperty().bind(host.widthProperty().multiply(WIDTH_RATIO));
        dialog.prefHeightProperty().bind(host.heightProperty().multiply(HEIGHT_RATIO));
        dialog.maxHeightProperty().bind(host.heightProperty().multiply(HEIGHT_RATIO));
    }

    public void setItem(Item item) {
        this.item = item;
        itemNameLabel.setText(item.getName());
        quantityField.setText(String.valueOf(item.getQty()));
        // TODO: titolo, descrizione, id, immagine, unità e categorie (dipendono dalla classe Item)
    }

    // ====== Chiusura ======
    @FXML
    private void onClose() {
        // rimuove i listener sulle dimensioni della dashboard, altrimenti restano in memoria
        dialog.prefWidthProperty().unbind();
        dialog.maxWidthProperty().unbind();
        dialog.prefHeightProperty().unbind();
        dialog.maxHeightProperty().unbind();

        if (root.getParent() instanceof Pane parent) {
            parent.getChildren().remove(root);
        }
    }

    // ====== Modalità lettura / modifica ======
    private void setEditing(boolean editing) {
        setShown(titleBox, editing);
        descriptionArea.setEditable(editing);
        quantityField.setEditable(editing);
        unitButton.setDisable(!editing);
        if (!editing) {
            setShown(unitMenu, false);
        }

        setShown(editButton, !editing);
        setShown(deleteButton, !editing);
        setShown(saveButton, editing);
        setShown(cancelEditButton, editing);
    }

    // visible e managed insieme, così il nodo nascosto non occupa spazio
    private void setShown(Node node, boolean shown) {
        node.setVisible(shown);
        node.setManaged(shown);
    }

    @FXML
    private void onEdit() {
        // salvo i valori attuali per poterli ripristinare
        savedTitle = titleField.getText();
        savedDescription = descriptionArea.getText();
        savedQuantity = quantityField.getText();
        setEditing(true);
    }

    @FXML
    private void onCancelEdit() {
        titleField.setText(savedTitle);
        descriptionArea.setText(savedDescription);
        quantityField.setText(savedQuantity);
        setEditing(false);
    }

    @FXML
    private void onSave() {
        // TODO: inviare le modifiche al server (serve l'endpoint di update), poi aggiornare i campi
        setEditing(false);
    }

    @FXML
    private void onDelete() {
        // TODO: chiedere conferma e chiamare l'endpoint di eliminazione
    }

    // ====== Unità ======
    @FXML
    private void onToggleUnitMenu() {
        setShown(unitMenu, !unitMenu.isVisible());
        // TODO: aggiungere un UnitOption.fxml per ogni tipo di quantità
    }

    // ====== Immagine ======
    @FXML private void onUploadImage() { }
    @FXML private void onRemoveImage() { }
    @FXML private void onRefreshImage() { }
    @FXML private void onSearchMetadata() { }
}