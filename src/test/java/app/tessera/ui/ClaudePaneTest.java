package app.tessera.ui;

import app.tessera.mcp.ClaudeChat;
import app.tessera.mcp.FakeClaude;
import app.tessera.settings.Theme;
import app.tessera.testing.Fx;
import javafx.scene.Node;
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
    private ClaudePane pane;
    private Stage stage;
    private boolean closed;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        var fake = new FakeClaude(directory);
        Fx.call(() -> {
            pane = new ClaudePane(listener -> new ClaudeChat(fake.launcher(), listener),
                    () -> Optional.of("andreat@dev-5"), () -> { }, () -> closed = true);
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

    private static <T> T quietly(java.util.concurrent.Callable<T> action) {
        try {
            return Fx.call(action);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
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
