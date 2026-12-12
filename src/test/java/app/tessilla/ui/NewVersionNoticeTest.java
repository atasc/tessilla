package app.tessilla.ui;

import app.tessilla.settings.Command;
import app.tessilla.terminal.Appearance;
import app.tessilla.terminal.LocalTerminal;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.terminal.UserPrompts;
import app.tessilla.testing.Fx;
import app.tessilla.testing.TestShell;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The bar of the tabs says when a newer version is out.
 */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class NewVersionNoticeTest {

  private final Themes themes = new Themes();
  private WorkspaceView view;
  private Stage stage;
  private int dismissed;

  @BeforeAll
  static void startToolkit() throws Exception {
    Fx.start();
  }

  @BeforeEach
  void open() throws Exception {
    Fx.call(() -> {
      view = new WorkspaceView(NewVersionNoticeTest::shell, Appearance.defaults(), _ -> true, () -> {
      });
      view.addIconCommand(Command.HOSTS, FontAwesomeSolid.SERVER, () -> {
      });
      stage = new Stage();
      stage.setScene(themes.install(new Scene(view, 900, 300)));
      stage.show();
      view.newTab();
      return null;
    });
  }

  @AfterEach
  void close() throws Exception {
    Fx.call(() -> {
      view.close();
      stage.close();
      return null;
    });
  }

  @Test
  void showsTheNewVersionBeforeTheButtonsOnTheRight() throws Exception {
    assertNull(Fx.call(() -> view.lookup("#new-version")));
    Fx.call(() -> {
      view.showNewVersion("0.38.0", "https://github.com/atasc/tessilla/releases/tag/v0.38.0", () -> dismissed++);
      return null;
    });
    var open = (Button) Fx.call(() -> view.lookup("#new-version"));
    assertEquals("Tessilla 0.38.0 disponibile", Fx.call(open::getText));
    // At the left of the buttons on the right, so they do not move.
    assertTrue(Fx.call(() -> {
      var notice = open.localToScene(open.getLayoutBounds());
      var hosts = view.lookupAll(".button").stream()
          .filter(node -> node.getParent() == open.getParent().getParent() && node.getAccessibleText() != null
              && node.getAccessibleText().equals(Command.HOSTS.label()))
          .findFirst().orElseThrow();
      return notice.getMaxX() <= hosts.localToScene(hosts.getLayoutBounds()).getMinX();
    }));
    Fx.save(Fx.snapshot(stage.getScene().getRoot()), "new-version");

    Fx.call(() -> {
      ((Button) view.lookup("#dismiss-new-version")).fire();
      return null;
    });
    assertEquals(1, dismissed);
    Fx.call(() -> {
      view.hideNewVersion();
      return null;
    });
    assertNull(Fx.call(() -> view.lookup("#new-version")));
  }

  private static TerminalSession shell(int columns, int rows, UserPrompts prompts) throws IOException {
    return LocalTerminal.open(TestShell.COMMAND, columns, rows);
  }
}
