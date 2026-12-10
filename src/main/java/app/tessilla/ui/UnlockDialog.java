package app.tessilla.ui;

import app.tessilla.vault.Vault;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.io.IOException;
import java.util.function.Consumer;

import static app.tessilla.i18n.Texts.tr;

/** Asks for the master password where the vault is needed, without going to the Credentials tab. */
public final class UnlockDialog {

    private static final double TEXT_WIDTH = 380;

    private UnlockDialog() {
    }

    /**
     * Asks for the master password until it is right or the user gives up. Unlocking derives a key,
     * so it does not run on the JavaFX thread; the dialog closes by itself if the vault is unlocked
     * elsewhere meanwhile.
     *
     * @param explanation why the vault is needed
     * @param style       gives the window the theme of the others
     * @return whether the vault is unlocked
     */
    public static boolean ask(Window owner, Consumer<Scene> style, Vault vault, String explanation) {
        if (vault.state() != Vault.State.LOCKED) {
            return vault.state() == Vault.State.UNLOCKED;
        }
        var message = new Label(explanation);
        message.setWrapText(true);
        message.setMaxWidth(TEXT_WIDTH);
        var password = new PasswordField();
        password.setId("unlock-password");
        var label = new Label(tr("credentialsPane.master"));
        label.setLabelFor(password);
        var error = Messages.message(new Label(""), Messages.Kind.ERROR);
        error.setId("unlock-error");
        error.setWrapText(true);
        error.setMaxWidth(TEXT_WIDTH);
        var content = new VBox(10, message, label, password, error);

        var unlock = new ButtonType(tr("credentialsPane.unlock"), ButtonBar.ButtonData.OK_DONE);
        var dialog = new Dialog<Boolean>();
        dialog.initOwner(owner);
        var pane = dialog.getDialogPane();
        style.accept(pane.getScene());
        dialog.setTitle("Tessilla");
        dialog.setHeaderText(tr("routeResolver.title"));
        pane.setContent(content);
        pane.getButtonTypes().setAll(unlock, new ButtonType(tr("common.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE));
        var button = (Button) pane.lookupButton(unlock);
        button.setId("unlock-button");
        button.disableProperty().bind(password.textProperty().isEmpty().or(content.disabledProperty()));
        dialog.setResultConverter(_ -> vault.state() == Vault.State.UNLOCKED);

        // The dialog stays open while the key is derived, and after a wrong password.
        button.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            var text = password.getText();
            password.clear();
            error.setText("");
            content.setDisable(true);
            Thread.ofVirtual().name("unlock").start(() -> {
                String problem = null;
                try {
                    vault.unlock(text);
                } catch (IOException | IllegalArgumentException e) {
                    problem = e.getMessage();
                } catch (OutOfMemoryError _) {
                    problem = tr("credentialsPane.noMemory");
                }
                var result = problem;
                Platform.runLater(() -> {
                    content.setDisable(false);
                    if (result == null) {
                        dialog.setResult(true);
                    } else {
                        error.setText(result);
                        password.requestFocus();
                    }
                });
            });
        });
        try (var _ = vault.onChange(() -> Platform.runLater(() -> {
            if (vault.state() == Vault.State.UNLOCKED && dialog.isShowing()) {
                dialog.setResult(true);
            }
        }))) {
            dialog.setOnShown(_ -> password.requestFocus());
            dialog.showAndWait();
        } finally {
            password.clear();
        }
        return vault.state() == Vault.State.UNLOCKED;
    }
}
