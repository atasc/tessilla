package app.tessera.ui;

import app.tessera.mcp.ChatHistory;
import app.tessera.mcp.ClaudeChat;
import app.tessera.mcp.FakeClaude;
import app.tessera.settings.Theme;
import app.tessera.testing.Fx;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.input.Clipboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class ClaudePaneTest {

    private static final String ANSWER = """
            ## Spazio su dev-5

            Il disco è pieno all'**89%**. I file più grandi sono in `/opt`:

            | Cartella | Spazio |
            |---|---|
            | /opt/chromium | 2,1G |
            | /root/software | 1,4G |

            1. Elimina i vecchi installer
            2. Ruota `catalina.out`

            ```bash
            du -sh /opt/* | sort -h
            ```
            """;

    @TempDir
    Path directory;

    private final Themes themes = new Themes();
    private final ChatHistory history = new ChatHistory(null);
    private ClaudePane pane;
    private Stage stage;
    private boolean closed;
    private int signIns;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        var fake = new FakeClaude(directory);
        Fx.call(() -> {
            pane = new ClaudePane(listener -> new ClaudeChat(fake.launcher(), listener), history,
                    () -> Optional.of("andreat@dev-5"), () -> { }, () -> signIns++,
                    () -> closed = true);
            stage = new Stage();
            stage.setScene(themes.install(new Scene(pane, 460, 760)));
            stage.show();
            return null;
        });
    }

    @AfterEach
    void close() throws Exception {
        Fx.call(() -> {
            pane.close();
            stage.close();
            return null;
        });
    }

    @Test
    void asksBeforeClaudeUsesATool() throws Exception {
        var context = (CheckBox) lookup("#claude-context");
        assertEquals("Indica la scheda attiva: andreat@dev-5", Fx.call(context::getText));
        Fx.call(() -> {
            ((TextArea) pane.lookup("#claude-input")).setText("quanto spazio c'è?");
            ((Button) pane.lookup("#claude-send")).fire();
            return null;
        });
        assertTrue(Fx.waitUntil(() -> pane.lookup("#claude-allow") != null, 10_000));
        assertTrue(texts().contains("Claude vuole usare tessera · run_command"), texts());
        assertTrue(texts().contains("df -h"), texts());
        assertTrue(lookup("#claude-allow-always") != null);
        Fx.save(Fx.snapshot(pane), "claude-pane-permission");

        Fx.call(() -> {
            ((Button) pane.lookup("#claude-allow")).fire();
            return null;
        });
        assertTrue(Fx.waitUntil(() -> texts().contains("Fatto"), 10_000), texts());
        assertTrue(texts().contains("Consentito"));
        assertTrue(Fx.waitUntil(() -> !quietly(() -> pane.lookup("#claude-stop").getParent().isVisible()), 5_000));
        Fx.call(() -> {
            pane.handle(new ClaudeChat.Text(ANSWER));
            return null;
        });
        Fx.save(Fx.snapshot(pane), "claude-pane-answer");
        assertTrue(texts().contains("Spazio su dev-5"));
        assertFalse(texts().contains("## "));
        assertFalse(texts().contains("`"), "Code inside bold text");

        // Drags from the start of the title to the middle of the paragraph, and copies.
        var answer = (MarkdownView) Fx.call(() -> pane.lookupAll(".claude-answer").stream()
                .reduce((first, second) -> second).orElseThrow());
        Fx.call(() -> {
            var title = answer.getChildren().get(0).localToScene(answer.getChildren().get(0).getLayoutBounds());
            var paragraph = answer.getChildren().get(1).localToScene(answer.getChildren().get(1).getLayoutBounds());
            mouse(answer, MouseEvent.MOUSE_PRESSED, title.getMinX() + 1, title.getCenterY());
            mouse(answer, MouseEvent.MOUSE_DRAGGED, paragraph.getMinX() + 60, paragraph.getMinY() + 4);
            mouse(answer, MouseEvent.MOUSE_RELEASED, paragraph.getMinX() + 60, paragraph.getMinY() + 4);
            return null;
        });
        var selected = Fx.call(answer::selectedText);
        assertTrue(selected.startsWith("Spazio su dev-5\nIl disco"), selected);
        Fx.save(Fx.snapshot(pane), "claude-pane-selection");
        Fx.call(() -> {
            Event.fireEvent(answer, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.C, false, true, false, false));
            return Clipboard.getSystemClipboard().getString();
        });
        assertEquals(selected, Fx.call(() -> Clipboard.getSystemClipboard().getString()));
        Fx.call(() -> {
            answer.selectAll();
            return null;
        });
        var all = Fx.call(answer::selectedText);
        assertTrue(all.contains("/opt/chromium") && all.endsWith("du -sh /opt/* | sort -h"), all);
        assertTrue(all.contains("Elimina i vecchi installer"), all);

        // The user's own messages can be selected too.
        var mine = (MarkdownView) Fx.call(() -> pane.lookup(".claude-user"));
        Fx.call(() -> {
            mine.selectAll();
            return null;
        });
        assertEquals("quanto spazio c'è?", Fx.call(mine::selectedText));

        for (var theme : new Theme[]{Theme.DARK}) {
            Fx.call(() -> {
                themes.set(theme);
                return null;
            });
            Fx.save(Fx.snapshot(pane), "claude-pane-" + theme);
        }
        Fx.call(() -> {
            ((Button) pane.lookup("#claude-close")).fire();
            return null;
        });
        assertTrue(closed);
    }

    @Test
    void offersToSignInWhenClaudeCannot() throws Exception {
        var fake = new FakeClaude(directory);
        var starts = fake.starts;
        Fx.call(() -> {
            pane.close();
            pane = new ClaudePane(listener -> new ClaudeChat(fake.launcher(), listener), history,
                    Optional::empty, () -> { }, () -> signIns++, () -> closed = true);
            stage.getScene().setRoot(pane);
            ((TextArea) pane.lookup("#claude-input")).setText("accedi");
            ((Button) pane.lookup("#claude-send")).fire();
            return null;
        });
        assertTrue(Fx.waitUntil(() -> pane.lookup("#claude-sign-in") != null, 10_000));
        assertTrue(Fx.waitUntil(() -> !quietly(() -> pane.lookup("#claude-stop").getParent().isVisible()), 5_000));
        var text = texts();
        assertEquals(text.indexOf("Not logged in"), text.lastIndexOf("Not logged in"), text);
        Fx.save(Fx.snapshot(pane), "claude-pane-sign-in");
        Fx.call(() -> {
            ((Button) pane.lookup("#claude-sign-in")).fire();
            return null;
        });
        assertEquals(1, signIns);

        // After signing in, the next message starts Claude again, in the same conversation.
        Fx.call(() -> {
            ((TextArea) pane.lookup("#claude-input")).setText("ancora");
            ((Button) pane.lookup("#claude-send")).fire();
            return null;
        });
        assertTrue(Fx.waitUntil(() -> pane.lookup("#claude-allow") != null, 10_000));
        assertEquals(List.of(List.of(), List.of("--resume", "s-1")), starts);
    }

    private static <T> T quietly(java.util.concurrent.Callable<T> action) {
        try {
            return Fx.call(action);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void bringsBackTheSentMessages() throws Exception {
        history.add("vecchio, da un'altra finestra");
        var input = (TextArea) lookup("#claude-input");
        for (var text : new String[]{"uno", "due\nseconda riga"}) {
            Fx.call(() -> {
                input.setText(text);
                ((Button) pane.lookup("#claude-send")).fire();
                return null;
            });
        }
        assertEquals(List.of("vecchio, da un'altra finestra", "uno", "due\nseconda riga"), history.entries());
        Fx.call(() -> {
            input.setText("bozza");
            input.positionCaret(5);
            return null;
        });
        assertEquals("due\nseconda riga", key(input, KeyCode.UP));
        // On the last line of a message the arrow moves the caret, as in any text.
        assertEquals("due\nseconda riga", key(input, KeyCode.UP));
        Fx.call(() -> {
            input.positionCaret(0);
            return null;
        });
        assertEquals("uno", key(input, KeyCode.UP));
        assertEquals("vecchio, da un'altra finestra", key(input, KeyCode.UP));
        assertEquals("vecchio, da un'altra finestra", key(input, KeyCode.UP));
        assertEquals("uno", key(input, KeyCode.DOWN));
        assertEquals("due\nseconda riga", key(input, KeyCode.DOWN));
        assertEquals("bozza", key(input, KeyCode.DOWN));
        assertEquals("due\nseconda riga", key(input, KeyCode.UP));
        assertEquals("bozza", key(input, KeyCode.ESCAPE));
    }

    /** Presses a key in the input, and gives its text after. */
    private static String key(TextArea input, KeyCode code) throws Exception {
        return Fx.call(() -> {
            Event.fireEvent(input, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false));
            return input.getText();
        });
    }

    private static void mouse(Node target, javafx.event.EventType<MouseEvent> type, double sceneX, double sceneY) {
        Event.fireEvent(target, new MouseEvent(type, sceneX, sceneY, sceneX, sceneY, MouseButton.PRIMARY, 1,
                false, false, false, false, true, false, false, false, false, false, null));
    }

    private Node lookup(String id) throws Exception {
        return Fx.call(() -> pane.lookup(id));
    }

    /** All the text in the panel, in order. */
    private String texts() {
        return quietly(() -> pane.lookupAll("*").stream().map(node -> switch (node) {
            case Label label -> label.getText();
            case TextArea area -> area.getText();
            case TextFlow flow -> flow.getChildren().stream().map(child -> child instanceof Text text ? text.getText() : "")
                    .collect(Collectors.joining());
            default -> "";
        }).filter(text -> text != null && !text.isEmpty()).collect(Collectors.joining("\n")));
    }
}
