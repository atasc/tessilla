package app.tessilla.ui;

import app.tessilla.storage.TextHistory;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static app.tessilla.i18n.Texts.tr;

/**
 * Asks for a command to run in the terminals. The commands run before are within reach of the
 * arrows and are kept after a restart, because the same ones come back often.
 */
public final class CommandDialog {

    private static final double TEXT_WIDTH = 420;

    private final Supplier<Window> owner;
    private final Consumer<Scene> style;
    private final TextHistory history;

    /**
     * @param owner where to show the window
     * @param style gives the window the theme of the others
     */
    public CommandDialog(Supplier<Window> owner, Consumer<Scene> style, TextHistory history) {
        this.owner = owner;
        this.style = style;
        this.history = history;
    }

    /**
     * Asks for a command, with the ones run before behind the arrows. The command that is run is
     * written down, so it comes back the next time.
     *
     * @return the command, or empty if the user gave up
     */
    public Optional<String> ask(String title, String explanation) {
        var field = new TextField();
        field.setId("command-field");
        field.setPrefColumnCount(42);
        HistoryField.install(field, history.entries());

        var message = new Label(explanation);
        message.setWrapText(true);
        message.setMaxWidth(TEXT_WIDTH);
        var hint = new Label(tr("commandDialog.hint"));
        hint.setWrapText(true);
        hint.setMaxWidth(TEXT_WIDTH);
        hint.getStyleClass().add("hint");

        var run = new ButtonType(tr("commandDialog.run"), ButtonBar.ButtonData.OK_DONE);
        var dialog = new Dialog<String>();
        dialog.initOwner(owner.get());
        var pane = dialog.getDialogPane();
        style.accept(pane.getScene());
        dialog.setTitle("Tessilla");
        dialog.setHeaderText(title);
        dialog.setResizable(true);
        pane.setContent(new VBox(10, message, field, hint));
        pane.getButtonTypes().setAll(run, new ButtonType(tr("common.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE));
        ((Button) pane.lookupButton(run)).disableProperty().bind(field.textProperty().map(String::isBlank));
        dialog.setResultConverter(type -> type == run ? field.getText() : null);
        dialog.setOnShown(_ -> field.requestFocus());

        var chosen = dialog.showAndWait().map(String::strip).filter(command -> !command.isEmpty());
        chosen.ifPresent(history::add);
        return chosen;
    }
}
