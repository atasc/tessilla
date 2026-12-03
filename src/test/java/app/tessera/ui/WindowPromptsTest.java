package app.tessera.ui;

import app.tessera.terminal.UserPrompts.Field;
import app.tessera.terminal.UserPrompts.Prompt;
import app.tessera.testing.Fx;
import javafx.scene.control.Button;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class WindowPromptsTest {

    private final Themes themes = new Themes();
    private final WindowPrompts prompts = new WindowPrompts(() -> null, themes::install, "Claude");

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @Test
    void theWindowIsAsLargeAsTheQuestion() throws Exception {
        var confirmation = new Prompt("Connessione richiesta da Claude",
                "Claude vuole aprire una connessione a dev-5.example.net (10.85.10.239), per eseguire comandi "
                        + "e gestire file.", List.of(), "Consenti");
        var answer = prompts.ask(confirmation);
        var stage = waitForWindow();
        assertEquals("Connessione richiesta da Claude", Fx.call(stage::getTitle));
        double width = Fx.call(() -> stage.getScene().getWidth());
        double height = Fx.call(() -> stage.getScene().getHeight());
        assertTrue(width >= 400 && width <= 520, "width " + width);
        // The text and the buttons, without empty space around them.
        assertTrue(height >= 100 && height <= 240, "height " + height);
        assertButtonsInside(stage);
        Fx.save(Fx.snapshot(stage.getScene().getRoot()), "window-prompt-confirmation");

        Fx.call(() -> {
            ((Button) stage.getScene().getRoot().lookupAll(".button").stream()
                    .filter(node -> "Consenti".equals(((Button) node).getText())).findFirst().orElseThrow()).fire();
            return null;
        });
        assertEquals(Optional.of(List.of()), answer.get());
        assertTrue(Fx.waitUntil(() -> !stage.isShowing(), 5_000));
    }

    @Test
    void showsLongQuestionsWhole() throws Exception {
        var answer = prompts.ask(new Prompt("Chiave dell'host sconosciuta",
                "Il server dev-5.example.net presenta una chiave che Tessera non conosce. ".repeat(6)
                        + "Controlla l'impronta prima di continuare.", List.of(new Field("Password", true)), "OK"));
        var stage = waitForWindow();
        assertButtonsInside(stage);
        Fx.save(Fx.snapshot(stage.getScene().getRoot()), "window-prompt-long");
        Fx.call(() -> {
            stage.close();
            return null;
        });
        assertEquals(Optional.empty(), answer.get());
    }

    /** The last row, with the buttons, is not cut: there is the margin of the card below it. */
    private static void assertButtonsInside(Stage stage) throws Exception {
        double bottom = Fx.call(() -> stage.getScene().getRoot().lookupAll(".button").stream()
                .mapToDouble(button -> button.localToScene(button.getLayoutBounds()).getMaxY()).max().orElseThrow());
        double height = Fx.call(() -> stage.getScene().getHeight());
        assertTrue(bottom <= height - 12, "buttons end at " + bottom + " in " + height);
    }

    @Test
    void namesWhoIsAskingWhenTheTitleDoesNot() throws Exception {
        var answer = prompts.ask(new Prompt("Password", "Per anna@db", List.of(new Field("Password", true)), "OK"));
        var stage = waitForWindow();
        assertEquals("Claude — Password", Fx.call(stage::getTitle));
        Fx.save(Fx.snapshot(stage.getScene().getRoot()), "window-prompt-password");
        Fx.call(() -> {
            stage.close();
            return null;
        });
        assertEquals(Optional.empty(), answer.get());
    }

    private static Stage waitForWindow() throws Exception {
        assertTrue(Fx.waitUntil(() -> {
            try {
                return Fx.call(() -> Window.getWindows().stream().anyMatch(window -> window.getScene() != null
                        && window.getScene().getRoot() instanceof PromptForm));
            } catch (Exception e) {
                return false;
            }
        }, 5_000));
        return (Stage) Fx.call(() -> Window.getWindows().stream().filter(window -> window.getScene() != null
                && window.getScene().getRoot() instanceof PromptForm).findFirst().orElseThrow());
    }
}
