package app.tessilla.ui;

import app.tessilla.testing.Fx;
import app.tessilla.vault.TestVaults;
import app.tessilla.vault.Vault;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static app.tessilla.testing.Fx.get;
import static app.tessilla.testing.Fx.run;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(40)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class UnlockDialogTest {

    private static final String MASTER = "password-principale";

    @TempDir
    Path directory;

    private final Themes themes = new Themes();
    private Vault vault;
    private Stage owner;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        vault = TestVaults.at(directory.resolve("vault.json"));
        vault.create(MASTER);
        vault.lock();
        run(() -> {
            owner = new Stage();
            owner.setScene(new Scene(new StackPane(), 300, 200));
            owner.show();
        });
    }

    @AfterEach
    void close() throws Exception {
        run(() -> {
            findDialog().ifPresent(Window::hide);
            owner.close();
        });
    }

    @Test
    void staysOpenAfterAWrongPasswordAndUnlocks() throws Exception {
        var unlocked = ask();
        type("sbagliata");
        press();
        Fx.await("no error", () -> !find(Label.class, "#unlock-error").getText().isEmpty());
        assertTrue(dialog().isPresent(), "the dialog must stay open");
        assertEquals("", lookup(PasswordField.class, "#unlock-password").getText());
        assertEquals(Vault.State.LOCKED, vault.state());
        Fx.save(Fx.snapshot(dialog().orElseThrow().getScene().getRoot()), "unlock-dialog-error");

        type(MASTER);
        press();
        assertTrue(unlocked.get(10, TimeUnit.SECONDS));
        assertEquals(Vault.State.UNLOCKED, vault.state());
        assertTrue(dialog().isEmpty());
    }

    @Test
    void givingUpLeavesTheVaultLocked() throws Exception {
        var unlocked = ask();
        assertTrue(get(() -> find(Button.class, "#unlock-button").isDisabled()), "nothing typed yet");
        run(() -> findDialog().orElseThrow().hide());
        assertFalse(unlocked.get(10, TimeUnit.SECONDS));
        assertEquals(Vault.State.LOCKED, vault.state());
    }

    @Test
    void closesWhenTheVaultIsUnlockedElsewhere() throws Exception {
        var unlocked = ask();
        vault.unlock(MASTER);
        assertTrue(unlocked.get(10, TimeUnit.SECONDS));
        assertTrue(dialog().isEmpty());
    }

    @Test
    void asksNothingWhenTheVaultIsAlreadyOpen() throws Exception {
        vault.unlock(MASTER);
        assertTrue(Fx.call(() -> UnlockDialog.ask(owner, themes::install, vault, "Serve il vault")));
    }

    /** Shows the dialog without waiting for it, which would block the JavaFX thread of the test. */
    private CompletableFuture<Boolean> ask() throws Exception {
        var result = new CompletableFuture<Boolean>();
        Platform.runLater(() -> result.complete(UnlockDialog.ask(owner, themes::install, vault, "Serve il vault")));
        Fx.await("no dialog", () -> findDialog().isPresent());
        return result;
    }

    private Optional<Window> dialog() {
        return get(this::findDialog);
    }

    /** On the JavaFX thread only. */
    private Optional<Window> findDialog() {
        return Window.getWindows().stream().filter(window -> window != owner && window.isShowing()
                && window.getScene() != null && window.getScene().lookup("#unlock-password") != null).findFirst();
    }

    /** On the JavaFX thread only. */
    private <T> T find(Class<T> type, String selector) {
        return type.cast(findDialog().orElseThrow().getScene().lookup(selector));
    }

    private <T> T lookup(Class<T> type, String selector) {
        return get(() -> find(type, selector));
    }

    private void type(String text) throws Exception {
        run(() -> find(PasswordField.class, "#unlock-password").setText(text));
    }

    private void press() throws Exception {
        run(() -> find(Button.class, "#unlock-button").fire());
    }
}
