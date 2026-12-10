package app.tessilla.ui;

import app.tessilla.settings.TerminalColors;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import static app.tessilla.i18n.Texts.tr;

/** Color schemes to choose from, with a search and an example of each one. */
final class SchemeList extends VBox {

    private final Consumer<TerminalColors> onChoose;
    private final Consumer<TerminalColors> onDelete;
    private final TextField search = new TextField();
    private final ListView<TerminalColors> list = new ListView<>();

    private List<TerminalColors> schemes = List.of();
    private List<TerminalColors> deletable = List.of();
    /** The scheme in use, or null. */
    private TerminalColors chosen;

    /** @param onDelete called only for the schemes that can be deleted */
    SchemeList(Consumer<TerminalColors> onChoose, Consumer<TerminalColors> onDelete) {
        super(8);
        this.onChoose = onChoose;
        this.onDelete = onDelete;
        search.setId("scheme-search");
        search.setPromptText(tr("schemeList.search"));
        search.textProperty().subscribe((_, _) -> refresh());
        // Otherwise this key would press the default button, which saves and closes the form of a host.
        search.setOnAction(_ -> { });
        list.setId("scheme-list");
        list.setCellFactory(_ -> new Cell());
        list.setPlaceholder(new Label(tr("schemeList.noMatches")));
        // Only moving in the list must not choose a scheme.
        list.setOnKeyPressed(event -> {
            var selected = list.getSelectionModel().getSelectedItem();
            if (selected != null && (event.getCode() == KeyCode.ENTER || event.getCode() == KeyCode.SPACE)) {
                event.consume();
                onChoose.accept(selected);
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);
        getChildren().addAll(search, list);
    }

    /**
     * @param current   the scheme in use, which may not be one of the schemes, or null
     * @param canDelete the schemes that can be deleted
     */
    void show(List<TerminalColors> available, TerminalColors current, List<TerminalColors> canDelete) {
        schemes = available;
        chosen = current;
        deletable = canDelete;
        refresh();
    }

    void scrollToChosen() {
        if (list.getItems().contains(chosen)) {
            list.scrollTo(chosen);
        }
    }

    private void refresh() {
        var words = search.getText().toLowerCase(Locale.ROOT).strip();
        var shown = schemes.stream()
                .filter(scheme -> scheme.name().toLowerCase(Locale.ROOT).contains(words))
                .toList();
        if (list.getItems().equals(shown)) {
            // Keeps the position in the list.
            list.refresh();
        } else {
            list.getItems().setAll(shown);
        }
        if (shown.contains(chosen)) {
            list.getSelectionModel().select(chosen);
        } else {
            list.getSelectionModel().clearSelection();
        }
    }

    private final class Cell extends ListCell<TerminalColors> {

        private final Label name = new Label();
        private final Node check = Icons.icon(FontAwesomeSolid.CHECK, "scheme-chosen");
        private final Button delete = Icons.button(FontAwesomeSolid.TRASH, "", tr("schemeList.delete"),
                () -> onDelete.accept(getItem()));
        private final HBox dots = new HBox();
        private final SchemePreview preview = new SchemePreview();
        private final VBox content;

        private Cell() {
            name.getStyleClass().add("scheme-name");
            check.managedProperty().bind(check.visibleProperty());
            delete.managedProperty().bind(delete.visibleProperty());
            delete.getStyleClass().add("delete-scheme");
            var spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            var header = new HBox(8, check, name, spacer, delete, dots);
            header.setAlignment(Pos.CENTER_LEFT);
            content = new VBox(6, header, preview);
            // Long previews must not make the list scroll sideways.
            setPrefWidth(0);
            preview.setMinWidth(0);
            setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && event.isStillSincePress() && getItem() != null) {
                    onChoose.accept(getItem());
                }
            });
        }

        @Override
        protected void updateItem(TerminalColors scheme, boolean empty) {
            super.updateItem(scheme, empty);
            if (empty || scheme == null) {
                setGraphic(null);
                setAccessibleText(null);
                return;
            }
            name.setText(scheme.name());
            check.setVisible(scheme.equals(chosen));
            delete.setVisible(deletable.contains(scheme));
            dots.getChildren().setAll(SchemePreview.dots(scheme));
            preview.show(scheme);
            setAccessibleText(check.isVisible() ? tr("schemeList.inUse", scheme.name()) : scheme.name());
            setGraphic(content);
        }
    }
}
