package app.tessilla.ui;

import app.tessilla.files.OperationLog;
import app.tessilla.mcp.McpActivity;
import app.tessilla.testing.Fx;
import javafx.scene.control.Label;
import javafx.scene.control.TableView;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class ActivityWindowTest {

    @TempDir
    Path directory;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @Test
    @SuppressWarnings("unchecked")
    void showsWhatAssistantsDoWhileTheyDoIt() throws Exception {
        var activity = new McpActivity(directory.resolve("mcp-activity.log"));
        var themes = new Themes();
        var window = new ActivityWindow(activity, themes::install);
        Fx.call(() -> {
            window.show(null);
            window.show(null);
            return null;
        });
        assertEquals(1L, Fx.call(() -> Window.getWindows().stream()
                .filter(open -> open.getScene().lookup("#mcp-activity") != null).count()));
        var stage = (Stage) Fx.call(() -> Window.getWindows().stream()
                .filter(open -> open.getScene().lookup("#mcp-activity") != null).findFirst().orElseThrow());
        var table = (TableView<OperationLog.Entry>) Fx.call(() -> stage.getScene().lookup("#log-table"));
        assertEquals("Attività degli assistenti", Fx.call(stage::getTitle));
        assertTrue(Fx.call(() -> ((Label) stage.getScene().lookup("#mcp-activity-file")).getText())
                .endsWith("mcp-activity.log"));

        var arguments = tools.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("command", "uptime");
        var call = activity.start("run_command", arguments);
        assertTrue(Fx.waitUntil(() -> table.getItems().size() == 1, 15_000));
        assertEquals(OperationLog.Outcome.RUNNING, table.getItems().getFirst().outcome());
        call.end(false, "up 3 days");
        assertTrue(Fx.waitUntil(() -> table.getItems().getFirst().outcome() == OperationLog.Outcome.DONE, 15_000));
        assertEquals("command=uptime", table.getItems().getFirst().target());

        Fx.call(() -> {
            window.close();
            return null;
        });
        assertTrue(Fx.call(() -> !stage.isShowing()));
    }
}
