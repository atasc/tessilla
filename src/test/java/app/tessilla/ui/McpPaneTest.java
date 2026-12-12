package app.tessilla.ui;

import app.tessilla.mcp.McpActivity;
import app.tessilla.mcp.McpService;
import app.tessilla.mcp.McpSettings;
import app.tessilla.mcp.TessillaTools;
import app.tessilla.testing.Fx;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class McpPaneTest {

  @TempDir
  Path directory;

  @BeforeAll
  static void startToolkit() throws Exception {
    Fx.start();
  }

  @Test
  @SuppressWarnings("unchecked")
  void choosesTheModelAndTheEffortOfClaude() throws Exception {
    var file = directory.resolve("mcp.json");
    var backend = (TessillaTools.Backend) Proxy.newProxyInstance(McpPaneTest.class.getClassLoader(),
        new Class<?>[]{TessillaTools.Backend.class}, (_, _, _) -> null);
    var service = new McpService(file, new McpActivity(null), backend, "test");
    service.start();
    var themes = new Themes();
    var stage = Fx.call(() -> {
      var pane = new McpPane(service, (_, _) -> true, () -> {
      });
      var window = new Stage();
      window.setScene(themes.install(new Scene(pane, 640, 760)));
      window.show();
      return window;
    });
    try {
      var root = Fx.call(() -> stage.getScene().getRoot());
      var model = (ComboBox<String>) Fx.call(() -> root.lookup("#mcp-model"));
      var effort = (ComboBox<String>) Fx.call(() -> root.lookup("#mcp-effort"));
      assertEquals("", Fx.call(() -> model.getEditor().getText()));
      assertEquals("Quello di Claude Code", Fx.call(() -> effort.getConverter().toString(effort.getValue())));

      Fx.call(() -> {
        model.getEditor().setText("opus");
        effort.setValue("xhigh");
        return null;
      });
      Fx.save(Fx.snapshot(root), "mcp-model-effort");
      Fx.call(() -> {
        ((Button) root.lookup("#mcp-save")).fire();
        return null;
      });
      var saved = McpSettings.load(file);
      assertEquals("opus", saved.model());
      assertEquals("xhigh", saved.effort());

      // A model that Claude Code would read as an option is refused, and nothing changes.
      Fx.call(() -> {
        model.getEditor().setText("opus --dangerously-skip-permissions");
        ((Button) root.lookup("#mcp-save")).fire();
        return null;
      });
      assertTrue(Fx.call(() -> ((Label) root.lookup("#mcp-error")).getText()).contains("opus --dangerously"));
      assertEquals("opus", McpSettings.load(file).model());
    } finally {
      Fx.call(() -> {
        stage.close();
        return null;
      });
      service.close();
    }
  }
}
