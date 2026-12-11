package app.tessilla.assistant;

import app.tessilla.plugin.api.AppWindow;
import app.tessilla.plugin.api.FileStore;
import app.tessilla.plugin.api.Program;
import app.tessilla.plugin.api.Registration;
import app.tessilla.testing.Fx;
import app.tessilla.ui.Themes;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The conversation moves between the side of the tabs and a window of its own, and goes on.
 */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class PanelPlaceTest {

  @TempDir
  Path directory;

  private final Themes themes = new Themes();
  private final BorderPane root = new BorderPane(new Region());
  private Stage main;
  private PanelPlace place;

  @BeforeAll
  static void startToolkit() throws Exception {
    Fx.start();
  }

  @BeforeEach
  void open() throws Exception {
    var fake = new FakeClaude(directory);
    Fx.call(() -> {
      main = new Stage();
      main.setScene(themes.install(new Scene(root, 1000, 700)));
      main.setX(40);
      main.setY(40);
      main.show();
      var pane = new ClaudePane(listener -> new ClaudeChat(fake.launcher(), listener), new History(),
          Optional::empty, () -> {
      }, () -> {
      }, _ -> Optional.empty(), () -> {
      }, () -> place.hide(), () -> "");
      place = new PanelPlace(new Window(), pane, themes::install);
      return null;
    });
  }

  @AfterEach
  void close() throws Exception {
    Fx.call(() -> {
      place.close();
      main.close();
      return null;
    });
  }

  @Test
  void movesToAWindowOfItsOwnAndBack() throws Exception {
    Fx.call(() -> {
      place.toggle();
      return null;
    });
    assertSame(place.pane(), Fx.call(root::getRight));
    assertEquals("Sposta il pannello in una finestra", Fx.call(() -> windowButton().getAccessibleText()));

    press("claude-window");
    var own = Fx.call(place::ownWindow);
    assertNotNull(own);
    assertNull(Fx.call(root::getRight));
    assertTrue(Fx.call(own::isShowing));
    assertSame(place.pane(), Fx.call(() -> own.getScene().getRoot()));
    assertEquals("Claude - Tessilla", Fx.call(own::getTitle));
    assertEquals("Rimetti il pannello accanto alle schede", Fx.call(() -> windowButton().getAccessibleText()));
    // The theme of Tessilla, as in the main window.
    assertEquals(Fx.call(() -> main.getScene().getStylesheets()), Fx.call(() -> own.getScene().getStylesheets()));
    Fx.save(Fx.snapshot(Fx.call(own::getScene).getRoot()), "claude-window");

    // Closed, it only hides; the command shows it again, still in its own window.
    press("claude-close");
    assertFalse(Fx.call(own::isShowing));
    Fx.call(() -> {
      place.toggle();
      return null;
    });
    assertTrue(Fx.call(own::isShowing));
    assertNull(Fx.call(root::getRight));

    press("claude-window");
    assertNull(Fx.call(place::ownWindow));
    assertFalse(Fx.call(own::isShowing));
    assertSame(place.pane(), Fx.call(root::getRight));
    assertEquals("Sposta il pannello in una finestra", Fx.call(() -> windowButton().getAccessibleText()));
  }

  private Button windowButton() {
    return (Button) place.pane().lookup("#claude-window");
  }

  private void press(String id) throws Exception {
    Fx.call(() -> {
      var button = (Button) place.pane().lookup("#" + id);
      assertTrue(button.isVisible(), id);
      button.fire();
      return null;
    });
  }

  /**
   * A main window with only the side panel.
   */
  private final class Window implements AppWindow {

    @Override
    public Stage stage() {
      return main;
    }

    @Override
    public Optional<Node> sidePanel() {
      return Optional.ofNullable(root.getRight());
    }

    @Override
    public void setSidePanel(Node panel) {
      root.setRight(panel);
    }

    @Override
    public Optional<String> focusedTitle() {
      return Optional.empty();
    }

    @Override
    public Tab openTab(Program program) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Tab openFiles(FileStore store) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Registration onClose(Runnable action) {
      return () -> {
      };
    }
  }
}
