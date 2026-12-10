package app.tessilla.ui;

import app.tessilla.terminal.UserPrompts.Field;
import app.tessilla.terminal.UserPrompts.Prompt;
import app.tessilla.testing.Fx;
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
                "Claude vuole aprire una connessione a dev-5.example.net (192.0.2.15), per eseguire comandi "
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
        assertTrue(Fx.waitUntil(() -> !stage.isShowing(), 15_000));
    }

    @Test
    void showsLongQuestionsWhole() throws Exception {
        var answer = prompts.ask(new Prompt("Chiave dell'host sconosciuta",
                "Il server dev-5.example.net presenta una chiave che Tessilla non conosce. ".repeat(6)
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

    @Test
    void showsWhatAFingerDoesUnderTheFields() throws Exception {
        var answer = prompts.ask(new Prompt("Sblocca il vault", "Le credenziali di questo host sono nel vault.",
                List.of(new Field("Password principale", true)), "Sblocca")
                .withFinger("Oppure appoggia il dito sul lettore di impronte."));
        var stage = waitForWindow();
        var finger = Fx.call(() -> (javafx.scene.control.Label) stage.getScene().getRoot().lookup("#prompt-finger"));
        assertEquals("Oppure appoggia il dito sul lettore di impronte.", Fx.call(finger::getText));
        assertTrue(Fx.call(() -> finger.getGraphic() instanceof org.kordamp.ikonli.javafx.FontIcon));
        // Under the password field, above the buttons.
        double fieldBottom = Fx.call(() -> {
            var field = stage.getScene().getRoot().lookup(".password-field");
            return field.localToScene(field.getLayoutBounds()).getMaxY();
        });
        assertTrue(Fx.call(() -> finger.localToScene(finger.getLayoutBounds()).getMinY()) >= fieldBottom);
        assertButtonsInside(stage);
        Fx.save(Fx.snapshot(stage.getScene().getRoot()), "window-prompt-finger");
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
        }, 15_000));
        return (Stage) Fx.call(() -> Window.getWindows().stream().filter(window -> window.getScene() != null
                && window.getScene().getRoot() instanceof PromptForm).findFirst().orElseThrow());
    }
}
