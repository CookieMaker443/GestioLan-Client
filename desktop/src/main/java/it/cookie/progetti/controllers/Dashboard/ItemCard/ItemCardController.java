package it.cookie.progetti.controllers.Dashboard.ItemCard;


import it.cookie.utils.network.item.Item;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

public class ItemCardController {
    // ciascuna card rappresenta un item, e ciascuna è responsabile di caricare la propria immagine

    // i nomi devono essere uguali agli fx:id dell'FXML, altrimenti il campo resta null
    @FXML private VBox card;                  // radice della card, serve per la classe "selected"
    @FXML private ImageView itemImage;
    @FXML private Label noImageLabel;
    @FXML private Label nameLabel;
    @FXML private FlowPane categoryDots;      // pallini colorati delle categorie
    @FXML private Node unitBadge;             // incluso con fx:include (UnitBadge.fxml)
    @FXML private Label quantityLabel;
    @FXML private Label selectedLabel;

    private Item item;

    public void setItem(Item item) {
        this.item = item;
        nameLabel.setText(item.getName());
        quantityLabel.setText(String.valueOf(item.getQty()));
        // TODO: immagine, pallini categoria e unitBadge (dipendono dalla classe Item)
    }

    // attiva/disattiva lo stato "selezionato" (modalità elimina)
    public void setSelected(boolean selected) {
        card.getStyleClass().remove("selected");
        if (selected) {
            card.getStyleClass().add("selected");
        }
        selectedLabel.setVisible(selected);
        selectedLabel.setManaged(selected);
    }

    public Item getItem() {
        return item;
    }

    // richiamato da FXML: onMouseClicked="#onCardClicked"
    @FXML
    private void onCardClicked(MouseEvent event) {
        // la dashboard è la radice della scena: il popup si aggiunge sopra di lei
        if (card.getScene().getRoot() instanceof StackPane host) {
            ItemCardPopupController.show(item, host);
        }
    }
}