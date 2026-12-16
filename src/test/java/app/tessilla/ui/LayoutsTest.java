package app.tessilla.ui;

import app.tessilla.settings.Command;
import app.tessilla.terminal.Appearance;
import app.tessilla.terminal.LocalTerminal;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.terminal.UserPrompts;
import app.tessilla.testing.Fx;
import app.tessilla.testing.TestShell;
import app.tessilla.workspace.LayoutLibrary;
import app.tessilla.workspace.LayoutLibrary.Layout;
import app.tessilla.workspace.SavedWorkspace;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Saving the arrangement of a window by name, and opening it again with its connections.
 */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class LayoutsTest {

  @TempDir
  Path directory;

  private final Themes themes = new Themes();
  private final List<String> opened = new ArrayList<>();
  private final List<String> problems = new ArrayList<>();
  private LayoutLibrary library;
  private WorkspaceView view;
  private Stage stage;

  @BeforeAll
  static void startToolkit() throws Exception {
    Fx.start();
  }

  @BeforeEach
  void open() throws Exception {
    library = new LayoutLibrary(directory.resolve("layouts.json"));
    Fx.call(() -> {
      view = new WorkspaceView(LayoutsTest::shell, Appearance.defaults(), _ -> true, () -> {
      });
      view.addIconCommand(Command.HOSTS, FontAwesomeSolid.SERVER, () -> {
      });
      stage = new Stage();
      stage.setScene(themes.install(new Scene(view, 900, 400)));
      stage.show();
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

  private static TerminalSession shell(int columns, int rows, UserPrompts prompts) throws IOException {
    return LocalTerminal.open(TestShell.COMMAND, columns, rows);
  }

  private LayoutsMenu menu(Optional<String> name, boolean replace) {
    return menu(name, true, replace);
  }

  private LayoutsMenu menu(Optional<String> name, boolean wholeWindow, boolean replace) {
    return new LayoutsMenu(library, view::save, saved -> view.restore(saved, this::session),
        (_, _) -> name.map(text -> new LayoutsMenu.Choice(text, wholeWindow)), _ -> replace, () -> {
        }, problems::add);
  }

  /**
   * Opens a local shell for every key, and writes the key down.
   */
  private TerminalSession.Factory session(String key) {
    opened.add(key);
    return LayoutsTest::shell;
  }

  @Test
  void savesTheWindowAndOpensItAgainBesideTheOtherTabs() throws Exception {
    Fx.call(() -> {
      view.newTab();
      view.newTab();
      return null;
    });
    var menu = menu(Optional.of("Due shell"), true);
    var items = Fx.call(menu::items);
    assertEquals(List.of("Nessuna disposizione salvata", "", "Salva la disposizione…",
        "Gestisci le disposizioni…"), items.stream().map(item -> item.getText() == null ? "" : item.getText()).toList());

    Fx.call(() -> {
      menu.saveCurrent();
      return null;
    });
    assertEquals(List.of(), problems);
    var saved = library.load();
    assertEquals("Due shell", saved.getFirst().name());
    assertEquals(2, saved.getFirst().tabs());

    // A click adds its tabs after the one shown, with a session for each pane.
    var open = Fx.call(() -> menu.items().stream().filter(item -> "layout-0".equals(item.getId())).findFirst()
        .orElseThrow());
    assertEquals("Due shell", open.getText());
    Fx.call(() -> {
      open.fire();
      return null;
    });
    assertEquals(4, Fx.call(() -> view.workspace().tabs().size()));
    assertEquals(2, opened.size());

    // The same name replaces it only if the user agrees.
    Fx.call(() -> {
      view.newTab();
      menu(Optional.of("due SHELL"), false).saveCurrent();
      return null;
    });
    assertEquals(2, library.load().getFirst().tabs());
    Fx.call(() -> {
      menu(Optional.of("due SHELL"), true).saveCurrent();
      return null;
    });
    assertEquals(5, library.load().getFirst().tabs());
    assertEquals("due SHELL", library.load().getFirst().name());
  }

  /**
   * By default a layout is the tab that is shown: the others of the window would open again with it.
   */
  @Test
  void savesOnlyTheTabThatIsShown() throws Exception {
    Fx.call(() -> {
      view.newTab();
      view.newTab();
      view.split(view.workspace().selectedTab().orElseThrow().focused(), app.tessilla.layout.Side.RIGHT);
      return null;
    });
    Fx.call(() -> {
      menu(Optional.of("Divisa"), false, true).saveCurrent();
      return null;
    });
    assertEquals(List.of(), problems);
    var saved = library.load().getFirst();
    assertEquals(1, saved.tabs());
    assertEquals(2, saved.panes());
    assertEquals(0, saved.workspace().selected());
  }

  @Test
  void asksWhetherToSaveTheTabOrTheWindow() throws Exception {
    for (int tabs : List.of(1, 3)) {
      var result = new java.util.concurrent.CompletableFuture<Optional<LayoutsMenu.Choice>>();
      javafx.application.Platform.runLater(() -> result.complete(
          LayoutsMenu.askName(stage, themes::install, "Salva la disposizione", "Disposizione 1", tabs)));
      Fx.await("no dialog", () -> dialog().isPresent());
      assertEquals(tabs > 1, Fx.get(() -> dialog().orElseThrow().getScene().lookup("#layout-window") != null));
      if (tabs > 1) {
        Fx.save(Fx.snapshot(Fx.get(() -> dialog().orElseThrow().getScene().getRoot())), "layout-save-choice");
        assertTrue(Fx.get(() -> ((javafx.scene.control.RadioButton) dialog().orElseThrow().getScene()
            .lookup("#layout-tab")).isSelected()), "the tab alone is not the default");
        Fx.run(() -> ((javafx.scene.control.RadioButton) dialog().orElseThrow().getScene()
            .lookup("#layout-window")).setSelected(true));
      }
      Fx.run(() -> ((javafx.scene.control.DialogPane) dialog().orElseThrow().getScene().getRoot())
          .lookupAll(".button").stream().map(Button.class::cast).filter(Button::isDefaultButton)
          .findFirst().orElseThrow().fire());
      assertEquals(Optional.of(new LayoutsMenu.Choice("Disposizione 1", tabs > 1)),
          result.get(10, java.util.concurrent.TimeUnit.SECONDS));
    }
  }

  private Optional<javafx.stage.Window> dialog() {
    return javafx.stage.Window.getWindows().stream().filter(window -> window != stage && window.isShowing()
        && window.getScene() != null && window.getScene().lookup("#layout-name") != null).findFirst();
  }

  @Test
  void saysWhenTheLibraryCannotBeRead() throws Exception {
    Files.writeString(directory.resolve("layouts.json"), "not json");
    var menu = menu(Optional.of("Web"), true);
    var first = Fx.call(() -> menu.items().getFirst());
    Fx.call(() -> {
      first.fire();
      view.newTab();
      menu.saveCurrent();
      return null;
    });
    assertEquals(2, problems.size());
    assertEquals("not json", Files.readString(directory.resolve("layouts.json")));
  }

  @Test
  void managesTheLibrary() throws Exception {
    var workspace = SavedWorkspace.of(app.tessilla.workspace.Workspace.EMPTY
        .addTab(new app.tessilla.workspace.TabId(1), new app.tessilla.layout.PaneId(1))
        .splitPane(new app.tessilla.layout.PaneId(1), app.tessilla.layout.Side.RIGHT,
            new app.tessilla.layout.PaneId(2)), pane -> "ssh:host-" + pane.value());
    library.save(List.of(new Layout("Web", workspace), new Layout("Database", workspace),
        new Layout("Backup", workspace)));
    var openedLayouts = new ArrayList<SavedWorkspace>();
    var deleteAsked = new ArrayList<String>();
    var window = new Stage[1];
    var pane = Fx.call(() -> {
      var created = new LayoutsPane(library, openedLayouts::add, name -> {
        deleteAsked.add(name);
        return true;
      }, () -> {
      });
      window[0] = new Stage();
      window[0].setScene(themes.install(new Scene(created, 520, 460)));
      window[0].show();
      return created;
    });
    @SuppressWarnings("unchecked")
    var list = (ListView<Layout>) Fx.call(() -> pane.lookup("#layouts"));
    assertEquals(0, Fx.call(() -> list.getSelectionModel().getSelectedIndex()));
    assertTrue(Fx.call(() -> pane.lookup("#layout-up").isDisabled()));
    Fx.save(Fx.snapshot(pane), "layouts-pane");

    Fx.call(() -> {
      ((TextField) pane.lookup("#layout-new-name")).setText("Siti web");
      ((Button) pane.lookup("#rename-layout")).fire();
      ((Button) pane.lookup("#layout-down")).fire();
      return null;
    });
    assertEquals(List.of("Database", "Siti web", "Backup"), names());

    Fx.call(() -> {
      ((TextField) pane.lookup("#layout-new-name")).setText("backup");
      ((Button) pane.lookup("#rename-layout")).fire();
      return null;
    });
    assertEquals(List.of("Database", "Siti web", "Backup"), names(), "two layouts cannot share a name");
    assertFalse(Fx.call(() -> ((javafx.scene.control.Label) pane.lookup("#layouts-error")).getText()).isEmpty());

    Fx.call(() -> {
      ((Button) pane.lookup("#delete-layout")).fire();
      ((Button) pane.lookup("#open-layout")).fire();
      return null;
    });
    assertEquals(List.of("Siti web"), deleteAsked);
    assertEquals(List.of("Database", "Backup"), names());
    assertEquals(1, openedLayouts.size(), "the one selected after the deletion");
    Fx.call(() -> {
      window[0].close();
      return null;
    });
  }

  private List<String> names() throws IOException {
    return library.load().stream().map(Layout::name).toList();
  }
}
