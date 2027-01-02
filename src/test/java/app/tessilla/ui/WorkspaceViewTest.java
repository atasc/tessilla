package app.tessilla.ui;

import app.tessilla.layout.PaneId;
import app.tessilla.layout.Side;
import app.tessilla.settings.Command;
import app.tessilla.settings.Settings;
import app.tessilla.settings.Shortcut;
import app.tessilla.settings.Theme;
import app.tessilla.terminal.Appearance;
import app.tessilla.terminal.LocalTerminal;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.testing.Fx;
import app.tessilla.testing.IsolatedInput;
import app.tessilla.testing.Menus;
import app.tessilla.testing.TestShell;
import app.tessilla.workspace.TabId;
import io.github.vlaaad.ghosttyfx.TerminalView;
import javafx.application.Platform;
import javafx.event.EventType;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;

import static app.tessilla.testing.Fx.get;
import static app.tessilla.testing.Fx.run;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Drives the real interface with real shells. Events are sent to the test window only.
 */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class WorkspaceViewTest {

  private final List<LocalTerminal> sessions = new CopyOnWriteArrayList<>();
  private final List<String> questions = new ArrayList<>();
  private boolean answer = true;
  private boolean emptied;
  private WorkspaceView view;
  private final Themes themes = new Themes();
  private Stage stage;
  private IsolatedInput input;

  @BeforeAll
  static void startToolkit() throws Exception {
    Fx.start();
  }

  @BeforeEach
  void open() throws Exception {
    Fx.call(() -> {
      view = new WorkspaceView((columns, rows, _) -> openShell(columns, rows), Appearance.defaults(), question -> {
        questions.add(question);
        return answer;
      }, () -> emptied = true);
      stage = new Stage();
      input = new IsolatedInput(stage);
      stage.setTitle("Tessilla UI test");
      stage.setScene(themes.install(new Scene(view, 1100, 720)));
      stage.show();
      view.newTab();
      return null;
    });
    awaitSessions(1);
  }

  @AfterEach
  void close() throws Exception {
    Fx.call(() -> {
      System.out.println(input.summary());
      view.close();
      stage.close();
      return null;
    });
    for (var session : sessions) {
      assertTrue(Fx.waitUntil(() -> !alive(session), 15_000), "session leaked");
    }
  }

  @Test
  void everyDragPathKeepsSessionsContentAndFocus() throws Exception {
    split(Side.RIGHT);
    split(Side.BOTTOM);
    run(view::newTab);
    awaitSessions(4);
    var panes = Fx.call(() -> view.workspace().panes().toList());
    var pids = sessions.stream().map(LocalTerminal::pid).toList();
    for (int i = 0; i < panes.size(); i++) {
      mark(panes.get(i), i);
    }
    PaneId a = panes.get(0);
    PaneId b = panes.get(1);
    PaneId c = panes.get(2);
    PaneId d = panes.get(3);
    TabId first = tabOf(a);
    TabId second = tabOf(d);
    save("drag-0-start");
    // The header says that it can be dragged; the terminal keeps its own pointer.
    assertEquals(javafx.scene.Cursor.HAND, Fx.call(() -> view.frame(a).header().getCursor()));
    assertEquals(null, Fx.call(() -> view.frame(a).terminal().getCursor()));

    run(() -> view.apply(view.workspace().select(first)));
    dragPane(a, inPane(c, 0.5, 0.9));
    check("pane beside pane", a, panes, pids);
    assertEquals(List.of(b, c, a), panesOf(first));

    dragPane(b, inPane(a, 0.5, 0.5));
    check("swap", b, panes, pids);
    assertEquals(List.of(a, c, b), panesOf(first));

    dragPane(b, inHeader(second, 0.5));
    check("pane onto tab header", b, panes, pids);
    assertEquals(List.of(d, b), panesOf(second));

    // Hover a header until its tab is previewed, then drop on one of its panes.
    press(header(d), center(header(d)));
    drag(header(d), inHeader(first, 0.5));
    assertTrue(Fx.waitUntil(() -> get(() -> view.shownTab().orElseThrow()).equals(first), 3_000), "no preview");
    assertEquals(second, Fx.call(() -> view.workspace().selected().orElseThrow()), "preview changed the state");
    layout();
    var inA = inPane(a, 0.5, 0.1);
    drag(header(d), inA);
    save("drag-1-preview");
    release(header(d), inA);
    check("pane into previewed tab", d, panes, pids);
    assertEquals(List.of(b), panesOf(second));
    assertTrue(panesOf(first).containsAll(List.of(a, c, d)));

    dragPane(c, inHeader(first, 0.05));
    check("pane to new tab", c, panes, pids);
    var third = tabOf(c);
    assertEquals(List.of(third, first, second), tabs());

    dragTab(second, inHeader(third, 0.05));
    check("reorder tabs", c, panes, pids);
    assertEquals(List.of(second, third, first), tabs());

    dragTab(first, inPane(c, 0.9, 0.5));
    assertEquals(List.of(second, third), tabs());
    assertEquals(List.of(c, d, a), panesOf(third));
    check("whole tab into pane", d, panes, pids);
    save("drag-2-end");

    for (int i = 0; i < panes.size(); i++) {
      assertEquals(1, occurrences(panes.get(i), "MARK" + i + "END"), "content of pane " + i);
    }
  }

  @Test
  void cancelledDragsChangeNothing() throws Exception {
    split(Side.RIGHT);
    run(view::newTab);
    awaitSessions(3);
    var panes = Fx.call(() -> view.workspace().panes().toList());
    var a = panes.get(0);
    var first = tabOf(a);
    var last = panes.get(2);
    var before = Fx.call(view::workspace);

    // Escape while another tab is previewed, then release over a valid target.
    press(header(last), center(header(last)));
    drag(header(last), inHeader(first, 0.5));
    assertTrue(Fx.waitUntil(() -> get(() -> view.shownTab().orElseThrow()).equals(first), 3_000), "no preview");
    layout();
    var target = inPane(a, 0.1, 0.5);
    drag(header(last), target);
    key(KeyCode.ESCAPE, false, false, false);
    drag(header(last), target);
    release(header(last), target);
    assertSame(before, Fx.call(view::workspace));
    assertEquals(tabOf(last), Fx.call(() -> view.shownTab().orElseThrow()));
    assertFocused(last);

    // Release outside of the window, on itself, and after a movement that is too short.
    dragPane(last, new Point2D(-50, -50));
    dragPane(last, inPane(last, 0.2, 0.7));
    press(header(last), center(header(last)));
    drag(header(last), center(header(last)).add(3, 3));
    release(header(last), center(header(last)).add(3, 3));
    assertSame(before, Fx.call(view::workspace));

    // A lost release must not block the keyboard.
    press(header(last), center(header(last)));
    drag(header(last), inHeader(first, 0.5));
    Fx.call(() -> {
      fire(view, MouseEvent.MOUSE_MOVED, new Point2D(300, 300), MouseButton.NONE, 0);
      return null;
    });
    assertSame(before, Fx.call(view::workspace));
    key(KeyCode.T, true, true, false);
    awaitSessions(4);
    assertEquals(3, tabs().size());
  }

  @Test
  void dividerFollowsThePointerAndResizesThePty() throws Exception {
    split(Side.RIGHT);
    var panes = Fx.call(() -> view.workspace().panes().toList());
    var left = sessions.get(0);
    assertTrue(Fx.waitUntil(() -> matchesView(panes.get(0), left), 15_000));
    int columns = left.size().columns();

    var handle = Fx.call(() -> view.area().lookup(".divider-handle"));
    var start = center(handle);
    press(handle, start);
    drag(handle, start.add(100, 0));
    layout();
    drag(handle, start.add(5_000, 0));
    layout();
    drag(handle, start.add(200, 0));
    layout();
    release(handle, start.add(200, 0));

    assertEquals(start.getX() + 200, center(handle).getX(), 1.5);
    assertTrue(Fx.waitUntil(() -> left.size().columns() > columns + 10
        && matchesView(panes.get(0), left), 15_000), "PTY not resized");
  }

  @Test
  void shortcutsWorkWithoutReachingTheTerminal() throws Exception {
    var a = Fx.call(() -> view.workspace().panes().findFirst().orElseThrow());
    key(KeyCode.E, true, true, false);
    awaitSessions(2);
    var b = focused();
    assertFocused(b);
    key(KeyCode.LEFT, false, false, true);
    assertFocused(a);
    key(KeyCode.RIGHT, false, true, true);
    assertEquals(List.of(b, a), panesOf(tabOf(a)));
    assertFocused(a);

    key(KeyCode.M, true, true, false);
    layout();
    assertFalse(Fx.call(() -> view.frame(b).isVisible()));
    key(KeyCode.M, true, true, false);
    layout();
    assertTrue(Fx.call(() -> view.frame(b).isVisible()));

    key(KeyCode.N, true, true, false);
    assertEquals(2, tabs().size());
    assertFocused(a);
    key(KeyCode.PAGE_UP, true, false, false);
    assertFocused(b);
    key(KeyCode.PAGE_DOWN, true, true, false);
    assertEquals(List.of(tabOf(a), tabOf(b)), tabs());

    key(KeyCode.W, true, true, false);
    assertEquals(List.of(tabOf(a)), tabs());
    assertFocused(a);
    mark(a, 7);
    assertEquals(2, sessions.size());
    assertTrue(questions.isEmpty());
  }

  @Test
  void appliesSettingsToOpenTerminals() throws Exception {
    var pane = focused();
    var hosts = new int[1];
    run(() -> view.addCommand(Command.HOSTS, () -> hosts[0]++));
    int columns = sessions.getFirst().size().columns();
    var shortcuts = new TreeMap<>(Settings.defaultShortcuts());
    shortcuts.put(Command.NEW_TAB, Shortcut.parse("Ctrl+Alt+F5"));
    shortcuts.remove(Command.HOSTS);
    run(() -> view.apply(new Settings("", 24, 15, true, Theme.SYSTEM, shortcuts)));
    assertTrue(Fx.waitUntil(() -> sessions.getFirst().size().columns() < columns
        && matchesView(pane, sessions.getFirst()), 15_000), "the font did not change");

    key(KeyCode.T, true, true, false);
    key(KeyCode.H, true, true, false);
    assertEquals(1, sessions.size());
    assertEquals(0, hosts[0]);
    key(KeyCode.F5, true, false, true);
    awaitSessions(2);
    assertEquals(24, Fx.call(() -> view.frame(focusedNow()).terminal().view().getFont().getSize()));
    run(() -> view.apply(Settings.DEFAULT));
    key(KeyCode.H, true, true, false);
    assertEquals(1, hosts[0]);
  }

  @Test
  void commandsStayOnTheRight() throws Exception {
    var hosts = Fx.call(() -> view.addCommand(Command.HOSTS, () -> {
    }));
    var last = Fx.call(() -> view.addIconCommand(Command.SETTINGS, "⋮", () -> {
    }));
    layout();
    double start = Fx.call(() -> hosts.localToScene(0, 0).getX());
    double end = Fx.call(() -> last.localToScene(last.getWidth(), 0).getX());
    assertTrue(start > 800, "start: " + start);
    assertEquals(Fx.call(() -> view.getWidth()) - 6, end, 1);
    save("commands-right");

    // With many tabs, the tabs become narrower and the buttons do not move.
    for (int i = 2; i <= 8; i++) {
      run(view::newTab);
      awaitSessions(i);
    }
    assertEquals(start, Fx.call(() -> hosts.localToScene(0, 0).getX()), 1);
    assertEquals(end, Fx.call(() -> last.localToScene(last.getWidth(), 0).getX()), 1);
    save("commands-many-tabs");
  }

  @Test
  void theMenuButtonStaysBesideTheTabsAndAsksForItsItems() throws Exception {
    var asked = new int[1];
    var connections = Fx.call(() -> view.addMenuButton(FontAwesomeSolid.PLUG, "Connessioni", () -> {
      asked[0]++;
      return List.of(new MenuItem("alfa"));
    }));
    var command = Fx.call(() -> view.addCommand(Command.HOSTS, () -> {
    }));
    layout();
    double beside = Fx.call(() -> connections.localToScene(0, 0).getX());
    assertTrue(beside < 300, "it must be next to the tabs, not with the commands: " + beside);
    assertTrue(beside < Fx.call(() -> command.localToScene(0, 0).getX()));
    assertEquals("Connessioni", Fx.call(() -> connections.getTooltip().getText()));
    save("connections-button");

    run(connections::fire);
    assertEquals(1, asked[0]);
    var menu = openMenus();
    assertEquals(List.of("alfa"), Fx.call(() -> menu.getFirst().getItems().stream()
        .map(MenuItem::getText).toList()));
    // Every time it opens, the items are asked for again: the hosts may have changed.
    run(connections::fire);
    assertEquals(2, asked[0]);
    assertEquals(1, openMenus().size(), "the menu opened before must have closed");
    openMenus().forEach(open -> Platform.runLater(open::hide));
  }

  /**
   * A menu is a window of its own.
   */
  private static List<ContextMenu> openMenus() throws Exception {
    return Fx.call(() -> Window.getWindows().stream()
        .filter(ContextMenu.class::isInstance).map(ContextMenu.class::cast).toList());
  }

  @Test
  void symbolsSayWhatTheyDoInTheirTooltip() throws Exception {
    var opened = new int[1];
    var button = Fx.call(() -> view.addIconCommand(Command.SETTINGS, "⋮", () -> opened[0]++));
    run(() -> view.apply(Settings.DEFAULT));
    assertEquals("⋮", Fx.call(button::getText));
    assertEquals("Impostazioni", Fx.call(button::getAccessibleText));
    assertEquals("Impostazioni - Ctrl+Shift+P", Fx.call(() -> button.getTooltip().getText()));
    run(button::fire);
    key(KeyCode.P, true, true, false);
    assertEquals(2, opened[0]);

    run(() -> view.apply(new Settings("", 14, 15, true, Theme.SYSTEM, Map.of())));
    assertEquals("Impostazioni", Fx.call(() -> button.getTooltip().getText()));
  }

  private PaneId focusedNow() {
    return view.workspace().selectedTab().orElseThrow().focused();
  }

  @Test
  void opensSeveralTabsAndStartsTheHiddenOnes() throws Exception {
    TerminalSession.Factory factory = (columns, rows, _) -> openShell(columns, rows);
    run(() -> view.openTabs(List.of()));
    assertEquals(1, tabs().size());
    run(() -> view.openTabs(List.of(factory, factory, factory)));
    // No other tab is shown before this: hidden sessions must start too.
    awaitSessions(4);
    assertEquals(4, tabs().size());
    assertEquals(tabs().get(1), Fx.call(() -> view.workspace().selectedTab().orElseThrow().id()));
    assertFocused(panesOf(tabs().get(1)).getFirst());
  }

  /**
   * A connection that takes a while: the tab is shown, and resized, before it is open.
   */
  private static final class SlowSession implements TerminalSession {
    final List<String> sizes = new CopyOnWriteArrayList<>();
    private final java.io.PipedOutputStream feed = new java.io.PipedOutputStream();
    private final java.io.PipedInputStream output;

    SlowSession(int columns, int rows) throws IOException {
      output = new java.io.PipedInputStream(feed);
      sizes.add(columns + "x" + rows);
    }

    @Override
    public java.io.InputStream output() {
      return output;
    }

    @Override
    public java.io.OutputStream input() {
      return java.io.OutputStream.nullOutputStream();
    }

    @Override
    public void resize(int columns, int rows, int widthPx, int heightPx) {
      sizes.add(columns + "x" + rows);
    }

    @Override
    public java.util.OptionalInt exitCode() {
      return java.util.OptionalInt.empty();
    }

    @Override
    public boolean busy() {
      return false;
    }

    @Override
    public void close() {
      try {
        feed.close();
      } catch (IOException _) {
      }
    }
  }

  /**
   * Connecting to several hosts at once: tabs that were never shown must not shrink to a few columns,
   * or the programs draw for that size and the text ends up mixed when the tab is shown.
   */
  @Test
  void hiddenTabsKeepAUsableSizeWhileTheyConnect() throws Exception {
    var slow = new CopyOnWriteArrayList<SlowSession>();
    TerminalSession.Factory factory = (columns, rows, _) -> {
      Thread.sleep(1000);
      var session = new SlowSession(columns, rows);
      slow.add(session);
      return session;
    };
    run(() -> view.openTabs(List.of(factory, factory, factory)));
    assertTrue(Fx.waitUntil(() -> slow.size() == 3, 10_000));
    Thread.sleep(500);
    var opened = tabs().subList(1, 4);
    for (var tab : opened) {
      run(() -> view.apply(view.workspace().select(tab)));
      var pane = panesOf(tab).getFirst();
      var expected = Fx.call(() -> {
        var size = terminalOf(pane).getTerminalSize();
        return size.columns() + "x" + size.rows();
      });
      assertTrue(Fx.waitUntil(() -> slow.stream().anyMatch(session -> session.sizes.getLast().equals(expected)),
          15_000), expected + " " + slow.stream().map(session -> session.sizes).toList());
    }
    for (var session : slow) {
      for (var size : session.sizes) {
        var parts = size.split("x");
        assertTrue(Integer.parseInt(parts[0]) >= 20 && Integer.parseInt(parts[1]) >= 10,
            "too small: " + session.sizes);
      }
      session.close();
    }
  }

  @Test
  void restoresTheLayoutWithNewSessions() throws Exception {
    split(Side.RIGHT);
    split(Side.BOTTOM);
    run(view::newTab);
    awaitSessions(4);
    run(() -> {
      var state = view.workspace();
      view.apply(state.rename(state.tabs().getFirst().id(), "lavoro").select(state.tabs().getFirst().id()));
    });
    var changes = new int[1];
    run(() -> view.setOnChange(() -> changes[0]++));
    run(() -> view.apply(view.workspace().focusNeighbor(Side.LEFT)));
    assertEquals(1, changes[0]);
    var saved = Fx.call(view::save);

    var keys = new ArrayList<String>();
    var other = Fx.call(() -> new WorkspaceView((columns, rows, _) -> openShell(columns, rows),
        Appearance.defaults(), _ -> true, () -> {
    }));
    try {
      // An unknown session must be refused before any shell starts.
      assertThrows(java.util.concurrent.ExecutionException.class, () -> Fx.call(() -> {
        other.restore(saved, key -> {
          if (keys.size() == 2) {
            throw new IllegalArgumentException("unknown");
          }
          keys.add(key);
          return (columns, rows, _) -> openShell(columns, rows);
        });
        return null;
      }));
      Thread.sleep(200);
      assertEquals(4, sessions.size());
      assertTrue(Fx.call(() -> other.workspace().tabs().isEmpty()));

      run(() -> {
        stage.getScene().setRoot(other);
        other.restore(saved, _ -> (columns, rows, _) -> openShell(columns, rows));
      });
      awaitSessions(8);
      assertEquals(saved, Fx.call(other::save));
      var restored = Fx.call(other::workspace);
      assertEquals("lavoro", restored.selectedTab().orElseThrow().name());
      assertEquals(3, restored.selectedTab().orElseThrow().root().panes().count());
      assertTrue(Fx.call(() -> Focus.isInside(other.frame(restored.selectedTab().orElseThrow().focused()))));
    } finally {
      run(other::close);
    }
  }

  @Test
  void asksBeforeInterruptingProgramsOnly() throws Exception {
    split(Side.RIGHT);
    var panes = Fx.call(() -> view.workspace().panes().toList());
    sendLine(panes.get(1), "sleep 300");
    assertTrue(Fx.waitUntil(() -> sessions.get(1).busy(), 15_000));

    answer = false;
    run(() -> view.closePane(panes.get(1)));
    run(() -> view.closeTab(tabOfNow(panes.get(1))));
    assertFalse(Fx.call(view::confirmClose));
    assertEquals(3, questions.size());
    assertTrue(alive(sessions.get(1)));

    run(() -> view.closePane(panes.get(0)));
    assertEquals(3, questions.size(), "an idle pane closes without questions");
    assertFalse(emptied);

    answer = true;
    run(() -> view.closePane(panes.get(1)));
    assertEquals(4, questions.size());
    // The last pane leaves a new local terminal: the window stays open.
    awaitSessions(3);
    assertFalse(emptied);
    assertEquals(1, tabs().size());
    assertTrue(Fx.waitUntil(() -> !alive(sessions.get(1)), 15_000));
  }

  @Test
  void backgroundSessionEndDoesNotStealFocus() throws Exception {
    split(Side.RIGHT);
    var panes = Fx.call(() -> view.workspace().panes().toList());
    sendLine(panes.get(0), "exit 0");
    assertTrue(Fx.waitUntil(() -> get(() -> view.frame(panes.get(0)).lookup(".session-ended") != null), 15_000));
    assertFocused(panes.get(1));
  }

  @Test
  void savesTheOutputOfATerminalToAFile(@TempDir Path directory) throws Exception {
    var pane = focused();
    // Without the file tools there is nowhere to ask where to save.
    assertTrue(Fx.call(() -> item(view.terminalMenu(pane), "Salva l'output in un file…").isDisable()));
    var answers = new FakeFileDialogs();
    run(() -> view.setFileTools(new FileTools(answers, app.tessilla.files.PartialFiles.inMemory(),
        app.tessilla.files.Places.inMemory(), new app.tessilla.files.Scratch(directory.resolve("appunti")),
        new app.tessilla.files.LocalPrograms("diff", "lp", "lpstat"))));
    // More lines than the window shows: those that scrolled away are saved too.
    sendLine(pane, "for i in $(seq 1 200); do echo riga$i; done; echo FI'N'E");
    assertTrue(Fx.waitUntil(() -> occurrences(pane, "FINE") >= 1, 15_000));

    var file = directory.resolve("output.txt");
    answers.copy = Optional.of(file);
    run(() -> item(view.terminalMenu(pane), "Salva l'output in un file…").fire());
    var saved = Files.readString(file);
    assertTrue(saved.contains("riga1\n"), saved);
    assertTrue(saved.contains("riga200\nFINE\n"), saved);
    assertFalse(saved.lines().anyMatch(line -> line.endsWith(" ")), "spaces at the end of a line");
    assertTrue(saved.endsWith("\n") && !saved.endsWith("\n\n"), "empty rows at the end");

    // A folder cannot be written as a file: the user is told.
    answers.copy = Optional.of(directory);
    run(() -> item(view.terminalMenu(pane), "Salva l'output in un file…").fire());
    assertEquals(1, answers.shown.size());
    assertTrue(answers.shown.getFirst().startsWith("Impossibile salvare l'output"), answers.shown.toString());
  }

  @Test
  void namesTheFileOfTheOutputAfterTheTerminalAndTheTime() {
    var time = java.time.LocalDateTime.of(2026, 12, 11, 15, 30, 5);
    assertEquals("andreat@dev-8-2026-12-11_153005.txt", WorkspaceView.outputFileName("andreat@dev-8: ~", time));
    assertEquals("output-2026-12-11_153005.txt", WorkspaceView.outputFileName(" ~/ ", time));
    assertEquals("riga\n\nfine\n", WorkspaceView.output("riga   \n\nfine  \n   \n\n"));
    assertEquals("", WorkspaceView.output("  \n\n"));
  }

  @Test
  void runsOneCommandInEveryTerminalOfTheTab() throws Exception {
    var alone = focused();
    // With one terminal only there is nothing to send around.
    assertTrue(Fx.call(() -> item(view.terminalMenu(alone),
        "Esegui su tutti i terminali del tab…").isDisable()));

    // The tab the user looks at has two terminals; the other one must stay out of this.
    split(Side.RIGHT);
    var shown = Fx.call(() -> view.workspace().selectedTab().orElseThrow().root().panes().toList());
    run(view::newTab);
    awaitSessions(3);
    var elsewhere = focused();
    run(() -> view.apply(view.workspace().select(tabOfNow(shown.getFirst()))));
    var asked = new ArrayList<String>();
    run(() -> view.setTextPrompt((_, explanation) -> {
      asked.add(explanation);
      return Optional.of("echo ovunque");
    }));
    var focused = focusedNow();

    run(view::runOnAllTerminals);
    for (var each : shown) {
      // The command that was typed, and what it printed.
      assertTrue(Fx.waitUntil(() -> occurrences(each, "ovunque") >= 2, 15_000), "pane " + each);
    }
    assertEquals(0, occurrences(elsewhere, "ovunque"), "the terminal of the other tab");
    assertEquals(List.of("Il comando viene scritto ed eseguito nei 2 terminali di questo tab. "
        + "Gli altri tab restano come sono."), asked);
    assertEquals(focused, focusedNow(), "the keyboard must not move");
  }

  @Test
  void terminalMenuSplitsOpensAndCloses() throws Exception {
    var a = focused();
    var first = tabOf(a);
    choose(() -> view.terminalMenu(a).getItems(), "Dividi", "A destra");
    awaitSessions(2);
    var right = focused();
    assertEquals(List.of(a, right), panesOf(first));
    choose(() -> view.terminalMenu(a).getItems(), "Dividi", "A sinistra");
    awaitSessions(3);
    assertEquals(List.of(focused(), a, right), panesOf(first));
    var left = focused();
    choose(() -> view.terminalMenu(right).getItems(), "Dividi", "Sopra");
    awaitSessions(4);
    assertEquals(List.of(left, a, focused(), right), panesOf(first));
    var top = focused();
    choose(() -> view.terminalMenu(right).getItems(), "Dividi", "Sotto");
    awaitSessions(5);
    assertEquals(List.of(left, a, top, right, focused()), panesOf(first));

    choose(() -> view.terminalMenu(a).getItems(), "Nuovo terminale");
    awaitSessions(6);
    assertEquals(2, tabs().size());
    choose(() -> view.terminalMenu(a).getItems(), "Chiudi");
    assertFalse(panesOf(first).contains(a));
    assertTrue(Fx.waitUntil(() -> !alive(sessions.get(0)), 15_000));

    // As with every other way to close a pane, a running program needs a confirmation.
    sendLine(right, "sleep 300");
    assertTrue(Fx.waitUntil(() -> sessions.get(1).busy(), 15_000));
    answer = false;
    choose(() -> view.terminalMenu(right).getItems(), "Chiudi");
    assertEquals(1, questions.size());
    assertTrue(panesOf(first).contains(right));
  }

  @Test
  void aTabShowsThatItsProgramCallsTheUser() throws Exception {
    var pane = focused();
    var first = tabOf(pane);
    run(view::newTab);
    awaitSessions(2);
    var second = tabOf(focused());
    assertEquals("", alertOn(first));
    assertTrue(Fx.waitUntil(() -> get(stage::isFocused), 5_000), "the window of the test is not active");

    sendLine(pane, "printf '\\a'");
    awaitAlert(first, "Il programma ha suonato la campanella");
    // The notification says more than the bell, which does not replace it.
    sendLine(pane, "printf '\\033]777;notify;Claude;Aspetta una risposta\\007\\a'");
    awaitAlert(first, "Claude: Aspetta una risposta");
    Thread.sleep(300);
    assertEquals("Claude: Aspetta una risposta", alertOn(first));
    assertEquals("", alertOn(second));
    for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
      run(() -> themes.set(theme));
      layout();
      save("tab-alert-" + theme);
    }

    // Looking at the tab is enough; the program in sight does not need to call.
    run(() -> view.apply(view.workspace().select(first)));
    awaitAlert(first, "");
    sendLine(pane, "printf '\\a'; echo VISTO'A'");
    assertTrue(Fx.waitUntil(() -> occurrences(pane, "VISTOA") == 1, 15_000));
    Thread.sleep(300);
    assertEquals("", alertOn(first));

    // A page hides the terminals, and closing it shows them again.
    var page = Fx.call(() -> view.openPage("Pagina", new javafx.scene.layout.Pane(), () -> {
    }));
    sendLine(pane, "printf '\\a'");
    awaitAlert(first, "Il programma ha suonato la campanella");
    run(page::close);
    awaitAlert(first, "");
  }

  @Test
  void notificationsReachTheDesktopOnlyWhileTessillaIsNotInUse() throws Exception {
    var notices = new java.util.concurrent.CopyOnWriteArrayList<String>();
    run(() -> view.setDesktopNotice((title, text) -> notices.add(title + "|" + text)));
    var pane = focused();
    run(view::newTab);
    awaitSessions(2);
    assertTrue(Fx.waitUntil(() -> get(stage::isFocused), 5_000), "the window of the test is not active");
    sendLine(pane, "printf '\\033]777;notify;;Uno\\007'");
    awaitAlert(tabOf(pane), "Uno");
    assertEquals(List.of(), notices);

    run(stage::hide);
    sendLine(pane, "printf '\\033]777;notify;;Due\\007'");
    awaitAlert(tabOf(pane), "Due");
    assertEquals(List.of(Fx.call(() -> view.frame(pane).title()) + "|Due"), notices);
    // A program that insists is shown on the tab only.
    sendLine(pane, "printf '\\033]777;notify;;Tre\\007'");
    awaitAlert(tabOf(pane), "Tre");
    assertEquals(1, notices.size());
    run(stage::show);
  }

  @Test
  void aTabShowsTheProgressOfItsProgram() throws Exception {
    var pane = focused();
    var tab = tabOf(pane);
    assertEquals("", progressOn(tab));
    sendLine(pane, "printf '\\033]9;4;1;45\\007'");
    awaitProgress(tab, "45%");
    save("tab-progress");
    split(Side.RIGHT);
    assertEquals("45%", progressOn(tab), "the active pane has none");
    sendLine(focused(), "printf '\\033]9;4;3\\007'");
    awaitProgress(tab, "…");
    sendLine(focused(), "printf '\\033]9;4;2;80\\007'");
    awaitProgress(tab, "80%");
    save("tab-progress-failed");
    sendLine(focused(), "printf '\\033]9;4;0\\007'");
    awaitProgress(tab, "45%");
    // Without news, as from a program that was killed.
    assertTrue(Fx.waitUntil(() -> progressOn(tab).isEmpty(), 20_000), () -> "progress: " + progressOn(tab));
  }

  private String progressOn(TabId tab) {
    return get(() -> view.tabBar().progressOn(tab));
  }

  private void awaitProgress(TabId tab, String text) throws Exception {
    assertTrue(Fx.waitUntil(() -> progressOn(tab).equals(text), 15_000), () -> "progress: " + progressOn(tab));
  }

  private String alertOn(TabId tab) {
    return get(() -> view.tabBar().alertOn(tab));
  }

  private void awaitAlert(TabId tab, String text) throws Exception {
    assertTrue(Fx.waitUntil(() -> alertOn(tab).equals(text), 15_000), () -> "alert: " + alertOn(tab));
  }

  @Test
  void rightClickAlwaysOpensTheMenu() throws Exception {
    split(Side.RIGHT);
    var pane = Fx.call(() -> view.workspace().panes().findFirst().orElseThrow());
    rightClick(pane, false);
    assertTrue(closeMenu(), "no menu");
    assertFocused(pane);

    sendLine(pane, "printf '\\e[?1000h\\e[?1006h'; cat");
    assertTrue(Fx.waitUntil(() -> get(() -> terminalOf(pane).isMouseTrackingEnabled()), 15_000));
    assertTrue(Fx.waitUntil(() -> sessions.get(0).busy(), 15_000));
    rightClick(pane, true);
    assertTrue(closeMenu(), "no menu with Shift");
    Thread.sleep(300);
    // The terminal shows the escape code of each click that the program receives.
    assertEquals(0, occurrences(pane, "[<"), "the program received the click for the menu");

    // With a real keyboard, Shift arrives before the click.
    run(() -> input.send(terminalOf(pane), keyEvent(KeyEvent.KEY_PRESSED, KeyCode.SHIFT, KeyEvent.CHAR_UNDEFINED,
        false, true, false)));
    rightClick(pane, true);
    assertTrue(closeMenu(), "no menu with the Shift key held");
    run(() -> input.send(terminalOf(pane), keyEvent(KeyEvent.KEY_RELEASED, KeyCode.SHIFT, KeyEvent.CHAR_UNDEFINED,
        false, false, false)));
    Thread.sleep(300);
    assertEquals(0, occurrences(pane, "[<"), "the program received the click for the menu");

    // Also without Shift: programs such as Claude Code have no use for the right button.
    rightClick(pane, false);
    assertTrue(closeMenu(), "no menu in a program that uses the mouse");
    assertFocused(pane);
    // Other buttons still reach the program.
    run(() -> {
      var node = terminalOf(pane);
      var point = inNodeNow(node, 0.5, 0.5);
      for (var type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) {
        input.send(node, new MouseEvent(type, point.getX(), point.getY(), point.getX(), point.getY(),
            MouseButton.PRIMARY, 1, false, false, false, false, type == MouseEvent.MOUSE_PRESSED,
            false, false, false, false, true, null));
      }
    });
    assertTrue(Fx.waitUntil(() -> occurrences(pane, "[<0;") > 0, 15_000), "left click not received");
    assertEquals(0, occurrences(pane, "[<2;"), "the program received a right click");
  }

  /**
   * JavaFX keeps a menu open when the click is on the node that opened it, here the whole terminal.
   */
  @Test
  void aClickOutsideTheMenuOnlyClosesIt() throws Exception {
    var pane = focused();
    useMouse(pane);
    for (var button : List.of(MouseButton.PRIMARY, MouseButton.MIDDLE)) {
      closesMenu(() -> rightClickNow(pane, true), () -> clickNow(terminalOf(pane), button));
      assertFocused(pane);
    }
    // Another right click moves the menu.
    assertEquals(1, Fx.call(() -> {
      rightClickNow(pane, true);
      rightClickNow(pane, true);
      int open = openMenusNow();
      hideMenus();
      return open;
    }));
    Thread.sleep(300);
    assertEquals(0, occurrences(pane, "[<"), "the program received the click that closed the menu");

    run(() -> clickNow(terminalOf(pane), MouseButton.PRIMARY));
    assertTrue(Fx.waitUntil(() -> occurrences(pane, "[<0;") == 2, 15_000), "the next click was lost");
  }

  /**
   * Also when it has just appeared: then it has no focus yet, and JavaFX handles the key in another way.
   */
  @Test
  void escapeOnlyClosesTheMenu() throws Exception {
    var pane = focused();
    sendLine(pane, "cat");
    assertTrue(Fx.waitUntil(() -> sessions.get(0).busy(), 15_000));
    for (int i = 0; i < 5; i++) {
      closesMenu(() -> rightClickNow(pane, false), this::escapeNow);
    }
    Thread.sleep(300);
    assertEquals(0, occurrences(pane, "^["), "the program received Escape");
    run(this::escapeNow);
    assertTrue(Fx.waitUntil(() -> occurrences(pane, "^[") == 1, 15_000), "the next Escape was lost");
  }

  @Test
  void aClickOnAnotherPaneOrTabOnlyClosesTheMenu() throws Exception {
    run(view::newTab);
    awaitSessions(2);
    split(Side.RIGHT);
    var panes = panesOf(tabs().getLast());
    var first = panes.getFirst();
    var second = panes.getLast();
    useMouse(second);
    run(() -> view.apply(view.workspace().focus(first)));
    layout();

    closesMenu(() -> rightClickNow(first, false), () -> clickNow(terminalOf(second), MouseButton.PRIMARY));
    assertFocused(first);
    var tab = tabHeader(tabs().getFirst());
    closesMenu(() -> rightClickNow(first, false), () -> clickNow(tab, MouseButton.PRIMARY));
    assertEquals(first, focused(), "the click that closes the menu must not select a tab");
    Thread.sleep(300);
    assertEquals(0, occurrences(second, "[<"), "the other program received the click");

    // Closing a menu with a key must not swallow the next click.
    closesMenu(() -> rightClickNow(first, false), this::escapeNow);
    run(() -> clickNow(terminalOf(second), MouseButton.PRIMARY));
    assertTrue(Fx.waitUntil(() -> occurrences(second, "[<0;") == 2, 15_000), "the next click was lost");
    // The active pane follows the focus only while the window is the active one on the desktop.
    assertTrue(Fx.call(() -> Focus.isInside(view.frame(second))));
  }

  @Test
  void showsAPageInATabOfItsOwn() throws Exception {
    var terminal = tabs().getFirst();
    var content = new javafx.scene.control.Label("Impostazioni di prova");
    var closed = new java.util.concurrent.atomic.AtomicInteger();
    var page = Fx.call(() -> view.openPage("Impostazioni", content, closed::incrementAndGet));
    layout();
    assertTrue(Fx.call(() -> content.isVisible() && content.getScene() != null), "the page is not shown");
    assertFalse(Fx.call(() -> view.area().isVisible()), "the terminals are still shown");
    var terminalHeader = tabHeader(terminal);
    var pageHeader = Fx.call(() -> view.tabBar().lookupAll(".page-header").stream().findFirst().orElseThrow());
    assertTrue(Fx.call(() -> isSelected(pageHeader)));
    assertFalse(Fx.call(() -> isSelected(terminalHeader)));
    // The page is not a terminal: it is not saved with the layout.
    assertEquals(1, Fx.call(() -> view.workspace().tabs().size()));

    // A click on a terminal shows the terminals, with the keyboard in them.
    run(() -> clickNow(terminalHeader, MouseButton.PRIMARY));
    assertTrue(Fx.call(() -> view.area().isVisible()));
    assertNull(Fx.call(content::getScene));
    assertTrue(Fx.call(() -> isSelected(terminalHeader)));
    assertFalse(Fx.call(() -> isSelected(pageHeader)));
    assertTrue(Fx.waitUntil(() -> get(() -> Focus.isInside(view.frame(focusedNow()))), 5_000), "focus lost");

    run(() -> clickNow(pageHeader, MouseButton.PRIMARY));
    assertTrue(Fx.call(page::isShown));
    // A new terminal is shown over the page.
    run(view::newTab);
    awaitSessions(2);
    assertFalse(Fx.call(page::isShown));
    assertTrue(Fx.call(page::isOpen));

    run(() -> clickNow(pageHeader, MouseButton.PRIMARY));
    run(() -> ((Button) pageHeader.lookup(".button")).fire());
    assertFalse(Fx.call(page::isOpen));
    assertEquals(1, closed.get());
    assertTrue(Fx.call(() -> view.tabBar().lookupAll(".page-header").isEmpty()));
    assertTrue(Fx.call(() -> view.area().isVisible()));
    run(page::close);
    assertEquals(1, closed.get(), "closed twice");

    // Closing the window closes its pages.
    Fx.call(() -> view.openPage("Altra", new javafx.scene.control.Label(), closed::incrementAndGet));
    run(view::close);
    assertEquals(2, closed.get());
  }

  private static boolean isSelected(Node header) {
    return header.getPseudoClassStates().stream().anyMatch(state -> state.getPseudoClassName().equals("selected"));
  }

  @Test
  void aClickOnAHeaderClosesItsMenuWithoutOtherEffects() throws Exception {
    run(view::newTab);
    awaitSessions(2);
    var selected = focused();
    var other = tabs().getFirst();
    var header = view.frame(selected).header();
    closesMenu(() -> Menus.request(input, header), () -> clickNow(header, MouseButton.PRIMARY));

    var tab = tabHeader(other);
    closesMenu(() -> Menus.request(input, tab), () -> clickNow(tab, MouseButton.PRIMARY));
    assertEquals(selected, focused(), "the click that closes the menu must not select the tab");
    run(() -> clickNow(tab, MouseButton.PRIMARY));
    assertEquals(other, tabOf(focused()), "the next click must work");

    // The button of the menu opens it and closes it.
    var button = view.frame(focused()).menuButton();
    closesMenu(button::fire, () -> clickNow(button, MouseButton.PRIMARY));
  }

  /**
   * Runs a program that receives the clicks. The terminal shows the escape code of each one.
   */
  private void useMouse(PaneId pane) throws Exception {
    sendLine(pane, "printf '\\e[?1000h\\e[?1006h'; cat");
    assertTrue(Fx.waitUntil(() -> get(() -> terminalOf(pane).isMouseTrackingEnabled()), 15_000));
    layout();
  }

  /**
   * Opens a menu and does something else in the same step. Otherwise, using the computer during the
   * test could take the focus from the window, and JavaFX would close the menu first.
   */
  private static void closesMenu(Runnable open, Runnable action) throws Exception {
    var menus = Fx.call(() -> {
      open.run();
      int before = openMenusNow();
      action.run();
      int after = openMenusNow();
      hideMenus();
      return List.of(before, after);
    });
    assertEquals(List.of(1, 0), menus, "open menus before and after");
  }

  private static int openMenusNow() {
    return (int) Window.getWindows().stream().filter(ContextMenu.class::isInstance).count();
  }

  private static void hideMenus() {
    List.copyOf(Window.getWindows()).stream().filter(ContextMenu.class::isInstance).forEach(Window::hide);
  }

  private void escapeNow() {
    for (var type : List.of(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
      input.send(stage.getScene().getFocusOwner(),
          keyEvent(type, KeyCode.ESCAPE, KeyEvent.CHAR_UNDEFINED, false, false, false));
    }
  }

  private void clickNow(Node node, MouseButton button) {
    var point = inNodeNow(node, 0.3, 0.3);
    for (var type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
      boolean down = type == MouseEvent.MOUSE_PRESSED;
      input.send(node, new MouseEvent(type, point.getX(), point.getY(), point.getX(), point.getY(), button, 1,
          false, false, false, false, down && button == MouseButton.PRIMARY,
          down && button == MouseButton.MIDDLE, false, false, false, true, null));
    }
  }

  @Test
  void theMenuOpensAndCopiesTheLinkUnderTheMouse() throws Exception {
    var pane = focused();
    var opened = new CopyOnWriteArrayList<String>();
    run(() -> view.frame(pane).terminal().setBrowser(opened::add));
    assertTrue(Fx.call(() -> view.terminalMenu(pane).getItems().stream()
        .noneMatch(item -> "Copia link".equals(item.getText()))), "no link under the mouse");
    // The quotes keep the end mark out of the command, so it appears only once the output is there.
    sendLine(pane, "clear; printf 'https://menu.test/x?a=1\\n%s\\n' LINK\"\"END");
    assertTrue(Fx.waitUntil(() -> occurrences(pane, "LINKEND") == 1, 15_000));
    // After "clear", the link is on the first row.
    moveOnFirstRow(pane);
    assertTrue(Fx.waitUntil(() -> get(() -> view.frame(pane).terminal().hoveredLink().isPresent()), 15_000),
        "the link is not under the mouse");
    setClipboard("");
    choose(() -> view.terminalMenu(pane).getItems(), "Copia link");
    assertEquals("https://menu.test/x?a=1", clipboard());
    choose(() -> view.terminalMenu(pane).getItems(), "Apri link");
    assertEquals(List.of("https://menu.test/x?a=1"), opened);

    // Also when the program uses the mouse, as Claude Code does: GhosttyFX then shows no links.
    sendLine(pane, "printf '\\e[?1000h'; cat");
    assertTrue(Fx.waitUntil(() -> get(() -> terminalOf(pane).isMouseTrackingEnabled()), 15_000));
    // GhosttyFX forgets the link when the mouse moves again.
    moveOnFirstRow(pane);
    assertNull(Fx.call(() -> terminalOf(pane).getHoveredLink()));
    setClipboard("");
    choose(() -> view.terminalMenu(pane).getItems(), "Copia link");
    assertEquals("https://menu.test/x?a=1", clipboard());
  }

  /**
   * Moves the mouse on the fourth column of the first row.
   */
  private void moveOnFirstRow(PaneId pane) throws Exception {
    run(() -> {
      var terminal = terminalOf(pane);
      var sample = new javafx.scene.text.Text("MMMMMMMMMM");
      sample.setFont(terminal.getFont());
      double height = terminal.getHeight() / terminal.getTerminalSize().rows();
      var point = terminal.localToScene(3.5 * sample.getLayoutBounds().getWidth() / 10, height / 2);
      input.send(terminal, new MouseEvent(MouseEvent.MOUSE_MOVED, point.getX(), point.getY(), 0, 0,
          MouseButton.NONE, 0, false, false, false, false, false, false, false, false, false, true, null));
    });
  }

  @Test
  void copiesAndPastesText() throws Exception {
    var pane = focused();
    setClipboard("");
    assertTrue(Fx.call(() -> disabled(pane, "Copia")));
    assertTrue(Fx.call(() -> disabled(pane, "Incolla")));
    // Only for connections.
    assertTrue(Fx.call(() -> view.terminalMenu(pane).getItems().stream()
        .noneMatch(item -> "Disconnetti".equals(item.getText()) || "Riconnetti".equals(item.getText()))));

    mark(pane, 3);
    run(() -> terminalOf(pane).selectAll());
    key(KeyCode.C, true, true, false);
    assertTrue(clipboard().contains("MARK3END"), clipboard());
    assertFalse(Fx.call(() -> terminalOf(pane).canCopySelection()));

    setClipboard("nothing yet");
    run(() -> terminalOf(pane).selectAll());
    choose(() -> view.terminalMenu(pane).getItems(), "Copia");
    assertTrue(clipboard().contains("MARK3END"), clipboard());

    setClipboard("echo PERCHÉ'_1'");
    choose(() -> view.terminalMenu(pane).getItems(), "Incolla");
    sendLine(pane, "");
    assertTrue(Fx.waitUntil(() -> occurrences(pane, "PERCHÉ_1") == 1, 15_000), "menu paste");
    setClipboard("echo PERCHÉ'_2'");
    key(KeyCode.V, true, true, false);
    sendLine(pane, "");
    assertTrue(Fx.waitUntil(() -> occurrences(pane, "PERCHÉ_2") == 1, 15_000), "shortcut paste");

    // Without a selection, Ctrl+C must still interrupt the program.
    sendLine(pane, "sleep 300");
    assertTrue(Fx.waitUntil(() -> sessions.get(0).busy(), 15_000));
    run(() -> input.send(stage.getScene().getFocusOwner(),
        keyEvent(KeyEvent.KEY_PRESSED, KeyCode.C, KeyEvent.CHAR_UNDEFINED, true, false, false)));
    assertTrue(Fx.waitUntil(() -> !sessions.get(0).busy(), 15_000), "not interrupted");

    sendLine(pane, "exit 0");
    assertTrue(Fx.waitUntil(() -> get(() -> view.frame(pane).lookup(".session-ended") != null), 15_000));
    assertTrue(Fx.call(() -> disabled(pane, "Incolla")), "nothing can be pasted in an ended session");
  }

  /**
   * A secret copied for a field must not be sent to the terminal beside it.
   */
  @Test
  void pasteGoesToTheFieldInUse() throws Exception {
    var pane = focused();
    var field = new TextField();
    run(() -> {
      view.setBottom(field);
      field.requestFocus();
    });
    setClipboard("segreto-inventato");
    key(KeyCode.V, true, true, false);
    assertEquals("segreto-inventato", Fx.call(field::getText));
    run(field::selectAll);
    setClipboard("");
    key(KeyCode.C, true, true, false);
    assertEquals("segreto-inventato", clipboard());

    // A button has the keyboard, so the text must go nowhere.
    var button = Fx.call(() -> {
      var other = new Button("altro");
      view.setBottom(other);
      other.requestFocus();
      return other;
    });
    assertTrue(Fx.call(button::isFocused) || Fx.call(() -> stage.getScene().getFocusOwner() == button));
    key(KeyCode.V, true, true, false);
    Thread.sleep(300);
    assertEquals(0, occurrences(pane, "segreto-inventato"));
  }

  /**
   * As the sign-in to Claude, opened by a button of the side panel: the code pasted goes to the tab.
   */
  @Test
  void aTabOpenedFromTheSidePanelCanTakeTheKeyboard() throws Exception {
    awaitSessions(1);
    var button = Fx.call(() -> {
      var signIn = new Button("Accedi");
      view.setSidePanel(signIn);
      return signIn;
    });
    // The split pane adds the panel to the scene at the next layout.
    assertTrue(Fx.waitUntil(() -> {
      try {
        return Fx.call(() -> {
          button.requestFocus();
          return stage.getScene().getFocusOwner() == button;
        });
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }, 15_000), "the button never had the keyboard");
    TerminalSession.Factory factory = (columns, rows, _) -> openShell(columns, rows);
    var opened = Fx.call(() -> view.openTab(factory));
    awaitSessions(2);
    Thread.sleep(500);
    // A tab opened by itself leaves the side panel alone.
    assertTrue(Fx.call(() -> stage.getScene().getFocusOwner() == button),
        "keyboard focus: " + Fx.call(() -> stage.getScene().getFocusOwner()));

    run(() -> view.focusTab(opened));
    var pane = focused();
    assertEquals(opened, tabOf(pane));
    assertFocused(pane);
    setClipboard("codice-incollato");
    key(KeyCode.V, true, true, false);
    assertTrue(Fx.waitUntil(() -> occurrences(pane, "codice-incollato") == 1, 15_000), "the paste went nowhere");
  }

  private TerminalView terminalOf(PaneId pane) {
    return view.frame(pane).terminal().view();
  }

  private boolean disabled(PaneId pane, String text) {
    return view.terminalMenu(pane).getItems().stream().filter(item -> text.equals(item.getText()))
        .findFirst().orElseThrow().isDisable();
  }

  private static void setClipboard(String text) throws Exception {
    run(() -> {
      var content = new ClipboardContent();
      content.putString(text);
      Clipboard.getSystemClipboard().setContent(content);
    });
  }

  private static String clipboard() throws Exception {
    return Fx.call(() -> String.valueOf(Clipboard.getSystemClipboard().getString()));
  }

  /**
   * Sends the events of a real right click, in the same order.
   */
  private void rightClick(PaneId pane, boolean shift) throws Exception {
    run(() -> rightClickNow(pane, shift));
  }

  private void rightClickNow(PaneId pane, boolean shift) {
    var node = terminalOf(pane);
    var point = inNodeNow(node, 0.5, 0.5);
    input.send(node, rightButton(MouseEvent.MOUSE_PRESSED, point, shift));
    Menus.request(input, node);
    input.send(node, rightButton(MouseEvent.MOUSE_RELEASED, point, shift));
    input.send(node, rightButton(MouseEvent.MOUSE_CLICKED, point, shift));
  }

  private static MouseEvent rightButton(EventType<MouseEvent> type, Point2D point, boolean shift) {
    return new MouseEvent(type, point.getX(), point.getY(), point.getX(), point.getY(), MouseButton.SECONDARY, 1,
        shift, false, false, false, false, false, type == MouseEvent.MOUSE_PRESSED,
        false, true, true, null);
  }

  /**
   * Returns whether a menu was open.
   */
  private static boolean closeMenu() throws Exception {
    return Fx.call(() -> {
      var menus = Window.getWindows().stream().filter(ContextMenu.class::isInstance).toList();
      menus.forEach(Window::hide);
      return !menus.isEmpty();
    });
  }

  @Test
  void menusAreReadableInBothThemes() throws Exception {
    split(Side.RIGHT);
    var pane = focused();
    var tab = tabHeader(tabOf(pane));
    for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
      run(() -> themes.set(theme));
      layout();
      Menus.assertReadable(() -> view.frame(pane).menuButton().fire(), theme, "menu-button");
      Menus.assertReadable(() -> Menus.request(input, view.frame(pane).header()), theme, "menu-pane");
      Menus.assertReadable(() -> Menus.request(input, tab), theme, "menu-tab");
      Menus.assertReadable(() -> Menus.request(input, terminalOf(pane)), theme, "menu-terminal");
    }
  }

  @Test
  void themeChangesOpenTerminalsAndTheOnesOpenedLater() throws Exception {
    split(Side.RIGHT);
    for (var theme : List.of(Theme.LIGHT, Theme.DARK, Theme.LIGHT)) {
      run(() -> themes.set(theme));
      split(Side.BOTTOM);
      layout();
      save("theme-" + theme);
      var expected = theme == Theme.DARK ? Appearance.defaults().dark() : Appearance.defaults().light();
      for (var pane : Fx.call(() -> view.workspace().panes().toList())) {
        assertEquals(expected.background(),
            Fx.call(() -> view.frame(pane).terminal().view().getTheme().background()));
      }
    }
  }

  @Test
  void newColorsReachTheOpenTerminals() throws Exception {
    split(Side.RIGHT);
    run(() -> themes.set(Theme.DARK));
    layout();
    var scheme = app.tessilla.terminal.ColorSchemes.community().getFirst();
    run(() -> view.apply(Settings.DEFAULT.withColors(
        app.tessilla.settings.ColorSettings.DEFAULT.withScheme(true, scheme))));
    for (var pane : Fx.call(() -> view.workspace().panes().toList())) {
      assertEquals(javafx.scene.paint.Color.web(scheme.background()),
          Fx.call(() -> terminalOf(pane).getTheme().background()));
    }
    run(() -> themes.set(Theme.LIGHT));
    layout();
    var pane = focused();
    assertEquals(Appearance.defaults().light().background(),
        Fx.call(() -> terminalOf(pane).getTheme().background()));
  }

  /**
   * As with the settings: the terminals come back with the colors chosen while they were hidden.
   */
  @Test
  void colorsChosenBehindAPageStayWhenItCloses() throws Exception {
    run(() -> themes.set(Theme.LIGHT));
    layout();
    var pane = focused();
    var page = Fx.call(() -> view.openPage("Settings", new javafx.scene.control.Label(), () -> { }));
    var scheme = app.tessilla.terminal.ColorSchemes.community().getFirst();
    run(() -> view.apply(Settings.DEFAULT.withColors(
        app.tessilla.settings.ColorSettings.DEFAULT.withScheme(false, scheme))));
    run(page::close);
    layout();
    assertBackground(scheme.background(), pane);
  }

  /**
   * The bar of the tabs and the headers take the colors of the chosen scheme: see the images.
   */
  @Test
  void theFrameFollowsTheChosenScheme() throws Exception {
    split(Side.RIGHT);
    run(view::newTab);
    awaitSessions(3);
    for (var name : List.of("Dracula", "Solarized Light", "Gruvbox Dark", "Nord")) {
      var scheme = app.tessilla.terminal.ColorSchemes.community().stream()
          .filter(candidate -> candidate.name().equals(name)).findFirst().orElseThrow();
      var colors = app.tessilla.settings.ColorSettings.DEFAULT.withScheme(true, scheme);
      run(() -> {
        themes.set(Theme.DARK);
        themes.setColors(colors);
        view.apply(Settings.DEFAULT.withColors(colors));
      });
      layout();
      save("frame-" + name.replace(' ', '-'));
    }
  }

  @Test
  void aHostCanHaveItsOwnColors() throws Exception {
    var schemes = app.tessilla.terminal.ColorSchemes.community();
    var general = schemes.getFirst();
    var own = schemes.getLast();
    var factory = new app.tessilla.terminal.TerminalSession.Factory() {
      @Override
      public app.tessilla.terminal.TerminalSession open(int columns, int rows,
                                                        app.tessilla.terminal.UserPrompts prompts)
          throws Exception {
        return openShell(columns, rows);
      }

      @Override
      public String key() {
        return "host:a";
      }
    };
    var local = focused();
    run(() -> {
      view.setSchemes(Map.of("host:a", own));
      view.openTab(factory);
    });
    var host = focused();
    var tessilla = Appearance.defaults();
    for (var theme : List.of(Theme.DARK, Theme.LIGHT)) {
      run(() -> themes.set(theme));
      layout();
      assertBackground(own.background(), host);
      assertEquals(tessilla.theme(theme == Theme.DARK ? javafx.application.ColorScheme.DARK
          : javafx.application.ColorScheme.LIGHT), Fx.call(() -> terminalOf(local).getTheme()));
    }

    // The other settings still reach the terminals of the host.
    run(() -> view.apply(new Settings("", 20, 15, true, Theme.LIGHT,
        app.tessilla.settings.ColorSettings.DEFAULT.withScheme(general).withPalette(true, false), Map.of(), Settings.DEFAULT_TRANSFERS,
        Settings.DEFAULT.language(), true, app.tessilla.settings.EditorSettings.DEFAULT, true, true, true)));
    assertBackground(own.background(), host);
    assertBackground(general.background(), local);
    assertEquals(20, Fx.call(() -> terminalOf(host).getFont().getSize()));
    assertEquals(256, Fx.call(() -> terminalOf(host).getTheme().palette().size()));

    // A change reaches the open terminals, and so does going back to the general scheme.
    run(() -> view.setSchemes(Map.of("host:a", schemes.get(3), "host:b", own)));
    assertBackground(schemes.get(3).background(), host);
    assertBackground(general.background(), local);
    run(() -> view.setSchemes(Map.of()));
    assertBackground(general.background(), host);
  }

  private void assertBackground(String color, PaneId pane) throws Exception {
    assertEquals(javafx.scene.paint.Color.web(color), Fx.call(() -> terminalOf(pane).getTheme().background()));
  }

  @Test
  void systemThemeFollowsTheDesktop() throws Exception {
    run(() -> themes.set(Theme.DARK));
    run(() -> themes.set(Theme.SYSTEM));
    assertEquals(Fx.call(() -> Platform.getPreferences().getColorScheme()),
        Fx.call(() -> stage.getScene().getPreferences().getColorScheme()));
  }

  @Test
  void theTabMenuClosesSeveralTabsAtOnce() throws Exception {
    for (int i = 0; i < 4; i++) {
      run(view::newTab);
    }
    awaitSessions(5);
    var all = tabs();
    var middle = all.get(2);
    // At the ends, there is nothing on one side.
    assertTrue(Fx.call(() -> item(view.tabMenu(all.getFirst()), "Chiudi i tab a sinistra").isDisable()));
    assertTrue(Fx.call(() -> item(view.tabMenu(all.getLast()), "Chiudi i tab a destra").isDisable()));

    choose(() -> view.tabMenu(middle).getItems(), "Chiudi i tab a destra");
    assertEquals(all.subList(0, 3), tabs());
    assertEquals(middle, Fx.call(() -> view.workspace().selectedTab().orElseThrow().id()));
    choose(() -> view.tabMenu(middle).getItems(), "Chiudi i tab a sinistra");
    assertEquals(List.of(middle), tabs());
    assertTrue(Fx.call(() -> item(view.tabMenu(middle), "Chiudi gli altri tab").isDisable()));
    assertTrue(Fx.waitUntil(() -> sessions.stream().filter(WorkspaceViewTest::alive).count() == 1, 15_000));

    // A running program asks once for all the tabs.
    run(view::newTab);
    run(view::newTab);
    awaitSessions(7);
    var busy = Fx.call(() -> view.workspace().tabs().getLast().focused());
    sendLine(busy, "sleep 300");
    assertTrue(Fx.waitUntil(() -> sessions.getLast().busy(), 15_000));
    answer = false;
    choose(() -> view.tabMenu(middle).getItems(), "Chiudi gli altri tab");
    assertEquals(List.of("Tab da chiudere: 2. Pannelli con programmi o connessioni attive: 1. Chiudere i tab?"),
        questions);
    assertEquals(3, tabs().size());
    answer = true;
    choose(() -> view.tabMenu(middle).getItems(), "Chiudi gli altri tab");
    assertEquals(List.of(middle), tabs());

    choose(() -> view.tabMenu(middle).getItems(), "Chiudi tutti i tab");
    // Closing every tab leaves a new local terminal instead of no window.
    assertEquals(1, tabs().size());
    assertFalse(tabs().contains(middle));
    assertFalse(Fx.call(() -> emptied));
  }

  private static MenuItem item(javafx.scene.control.ContextMenu menu, String text) {
    return menu.getItems().stream().filter(item -> text.equals(item.getText())).findFirst().orElseThrow();
  }

  @Test
  void menusOfferTheSameMovesAsDragging() throws Exception {
    split(Side.RIGHT);
    run(view::newTab);
    awaitSessions(3);
    var panes = Fx.call(() -> view.workspace().panes().toList());
    var a = panes.get(0);
    var first = tabOf(a);
    var second = tabOf(panes.get(2));

    choose(() -> view.paneMenu(a).getItems(), "Scambia con il pannello", "A destra");
    assertEquals(List.of(panes.get(1), a), panesOf(first));
    run(() -> view.apply(view.workspace().rename(second, "web_server")));
    choose(() -> view.paneMenu(a).getItems(), "Sposta in", "web_server");
    assertEquals(List.of(panes.get(2), a), panesOf(second));
    choose(() -> view.paneMenu(a).getItems(), "Sposta in", "Nuovo tab");
    assertEquals(3, tabs().size());
    choose(() -> view.tabMenu(tabOfNow(a)).getItems(), "Sposta a sinistra");
    assertEquals(List.of(first, tabOf(a), second), tabs());
    choose(() -> view.tabMenu(tabOfNow(a)).getItems(), "Unisci al tab", "web_server");
    assertEquals(List.of(panes.get(2), a), panesOf(second));
    assertFocused(a);
    assertEquals(3, sessions.size());
  }

  @Test
  void renamingKeepsKeysInTheFieldAndGivesFocusBack() throws Exception {
    var pane = focused();
    var tab = tabOf(pane);
    key(KeyCode.R, true, true, false);
    var field = (TextField) Fx.call(() -> view.lookup(".tab-header .text-field"));
    assertTrue(Fx.call(() -> Focus.isInside(field)));
    run(() -> {
      field.setText("  produzione ");
      field.fireEvent(new javafx.event.ActionEvent());
    });
    assertEquals("produzione", Fx.call(() -> view.workspace().tab(tab).name()));
    assertFocused(pane);

    key(KeyCode.R, true, true, false);
    var again = (TextField) Fx.call(() -> view.lookup(".tab-header .text-field"));
    run(() -> {
      again.setText("scartato");
      input.send(again, keyEvent(KeyEvent.KEY_PRESSED, KeyCode.ESCAPE, "", false, false, false));
    });
    assertEquals("produzione", Fx.call(() -> view.workspace().tab(tab).name()));
    assertFocused(pane);
  }

  // --- Helpers ---

  private TerminalSession openShell(int columns, int rows) throws IOException {
    var session = LocalTerminal.open(TestShell.COMMAND, columns, rows);
    sessions.add(session);
    return session;
  }

  private void split(Side side) throws Exception {
    int expected = sessions.size() + 1;
    run(() -> view.split(view.workspace().selectedTab().orElseThrow().focused(), side));
    awaitSessions(expected);
  }

  private void awaitSessions(int count) throws Exception {
    assertTrue(Fx.waitUntil(() -> sessions.size() == count, 15_000), "sessions: " + sessions.size());
    layout();
  }

  private void check(String step, PaneId focused, List<PaneId> panes, List<Long> pids) throws Exception {
    layout();
    assertEquals(panes.size(), sessions.size(), step + ": a session was opened");
    assertEquals(pids, sessions.stream().map(LocalTerminal::pid).toList(), step);
    assertTrue(sessions.stream().allMatch(WorkspaceViewTest::alive), step + ": a shell ended");
    assertEquals(panes.size(), Fx.call(() -> view.workspace().panes().distinct().count()).intValue(), step);
    assertEquals(focused, focused(), step);
    assertFocused(focused);
    assertTrue(Fx.waitUntil(() -> matchesView(focused, sessions.get(panes.indexOf(focused))), 15_000),
        step + ": PTY size differs from view size");
  }

  /**
   * Prints a marker that differs from the typed command, so only real output can match.
   */
  private void mark(PaneId pane, int number) throws Exception {
    sendLine(pane, "echo MARK" + number + "'E'ND");
    assertTrue(Fx.waitUntil(() -> occurrences(pane, "MARK" + number + "END") == 1, 15_000),
        "marker " + number + " not shown");
  }

  private void sendLine(PaneId pane, String command) throws Exception {
    assertTrue(Fx.waitUntil(() -> get(() -> view.frame(pane).terminal().view().sendText(command + "\r")), 15_000));
  }

  /**
   * Counts matches in the real contents of the terminal, scrollback included.
   */
  private int occurrences(PaneId pane, String text) {
    return get(() -> TerminalText.count(view.frame(pane).terminal().view(), text));
  }

  private boolean matchesView(PaneId pane, LocalTerminal session) {
    return get(() -> session.size().equals(view.frame(pane).terminal().view().getTerminalSize()));
  }

  private void assertFocused(PaneId pane) throws Exception {
    assertEquals(pane, focused());
    assertTrue(Fx.call(() -> Focus.isInside(view.frame(pane))), "keyboard focus is elsewhere: "
        + Fx.call(() -> stage.getScene().getFocusOwner()));
  }

  private PaneId focused() throws Exception {
    return Fx.call(this::focusedNow);
  }

  private TabId tabOf(PaneId pane) throws Exception {
    return Fx.call(() -> tabOfNow(pane));
  }

  private TabId tabOfNow(PaneId pane) {
    return view.workspace().tabOf(pane).id();
  }

  private List<TabId> tabs() throws Exception {
    return Fx.call(() -> view.workspace().tabs().stream().map(tab -> tab.id()).toList());
  }

  private List<PaneId> panesOf(TabId tab) throws Exception {
    return Fx.call(() -> view.workspace().tab(tab).root().panes().toList());
  }

  private void choose(Callable<List<MenuItem>> items, String... path) throws Exception {
    Fx.call(() -> {
      var current = items.call();
      for (int i = 0; i < path.length; i++) {
        var text = path[i];
        var item = current.stream().filter(candidate -> text.equals(candidate.getText())).findFirst()
            .orElseThrow(() -> new AssertionError("No menu item " + text));
        assertFalse(item.isDisable(), text);
        if (i == path.length - 1) {
          item.fire();
        } else {
          current = ((Menu) item).getItems();
        }
      }
      return null;
    });
    layout();
  }

  private void dragPane(PaneId pane, Point2D target) throws Exception {
    dragNode(header(pane), target);
  }

  private void dragTab(TabId tab, Point2D target) throws Exception {
    dragNode(tabHeader(tab), target);
  }

  private void dragNode(Node node, Point2D target) throws Exception {
    press(node, center(node));
    drag(node, center(node).add(10, 10));
    drag(node, target);
    release(node, target);
    layout();
  }

  private Node header(PaneId pane) throws Exception {
    return Fx.call(() -> view.frame(pane).header());
  }

  private Node tabHeader(TabId tab) throws Exception {
    return Fx.call(() -> view.tabBar().lookupAll(".tab-header").stream()
        .filter(node -> ((TabBar.Header) node).tabId().equals(tab)).findFirst().orElseThrow());
  }

  private Point2D center(Node node) throws Exception {
    return inNode(node, 0.5, 0.5);
  }

  private Point2D inHeader(TabId tab, double x) throws Exception {
    return inNode(tabHeader(tab), x, 0.5);
  }

  private Point2D inPane(PaneId pane, double x, double y) throws Exception {
    return Fx.call(() -> {
      assertTrue(view.frame(pane).isVisible(), "target pane is hidden");
      return inNodeNow(view.frame(pane), x, y);
    });
  }

  private Point2D inNode(Node node, double x, double y) throws Exception {
    return Fx.call(() -> inNodeNow(node, x, y));
  }

  private static Point2D inNodeNow(Node node, double x, double y) {
    var bounds = node.getLayoutBounds();
    return node.localToScene(bounds.getMinX() + bounds.getWidth() * x, bounds.getMinY() + bounds.getHeight() * y);
  }

  private void press(Node node, Point2D point) throws Exception {
    mouse(node, MouseEvent.MOUSE_PRESSED, point);
  }

  private void drag(Node node, Point2D point) throws Exception {
    mouse(node, MouseEvent.MOUSE_DRAGGED, point);
  }

  private void release(Node node, Point2D point) throws Exception {
    mouse(node, MouseEvent.MOUSE_RELEASED, point);
  }

  private void mouse(Node node, EventType<MouseEvent> type, Point2D point) throws Exception {
    run(() -> fire(node, type, point, MouseButton.PRIMARY, 1));
  }

  private void fire(Node node, EventType<MouseEvent> type, Point2D point, MouseButton button, int clicks) {
    boolean down = button == MouseButton.PRIMARY && type != MouseEvent.MOUSE_RELEASED;
    input.send(node, new MouseEvent(type, point.getX(), point.getY(), point.getX(), point.getY(),
        button, clicks, false, false, false, false, down, false, false, false, false, false, null));
  }

  /**
   * Sends a key to the focused node, with the typed event that follows it on a real keyboard.
   */
  private void key(KeyCode code, boolean ctrl, boolean shift, boolean alt) throws Exception {
    for (var type : List.of(KeyEvent.KEY_PRESSED, KeyEvent.KEY_TYPED, KeyEvent.KEY_RELEASED)) {
      run(() -> input.send(stage.getScene().getFocusOwner(), keyEvent(type,
          type == KeyEvent.KEY_TYPED ? KeyCode.UNDEFINED : code,
          type == KeyEvent.KEY_TYPED ? "x" : KeyEvent.CHAR_UNDEFINED, ctrl, shift, alt)));
    }
    layout();
  }

  private static KeyEvent keyEvent(EventType<KeyEvent> type, KeyCode code, String character,
                                   boolean ctrl, boolean shift, boolean alt) {
    return new KeyEvent(type, character, "", code, shift, ctrl, alt, false);
  }

  private void layout() throws Exception {
    run(() -> {
      view.applyCss();
      view.layout();
    });
  }

  private void save(String name) throws Exception {
    Thread.sleep(300);
    Fx.save(Fx.snapshot(view), "workspace-" + name);
  }

  private static boolean alive(LocalTerminal session) {
    return ProcessHandle.of(session.pid()).map(ProcessHandle::isAlive).orElse(false);
  }
}
