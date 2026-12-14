package app.tessilla.ui;

import app.tessilla.layout.PaneId;
import app.tessilla.layout.Side;
import app.tessilla.terminal.Appearance;
import app.tessilla.terminal.LocalTerminal;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.testing.Fx;
import app.tessilla.testing.IsolatedInput;
import app.tessilla.testing.TestShell;
import app.tessilla.workspace.TabId;
import app.tessilla.workspace.TabState;
import javafx.event.EventType;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;

import static app.tessilla.testing.Fx.run;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Moves real shells between real windows.
 */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class MultipleWindowsTest implements Windows {

  private record Open(Stage stage, WorkspaceView view, IsolatedInput input) {
  }

  private static final double WINDOW_WIDTH = 600;
  private static final double WINDOW_GAP = 60;

  private final List<LocalTerminal> sessions = new CopyOnWriteArrayList<>();
  private final List<Open> windows = new ArrayList<>();
  private WorkspaceView first;

  @BeforeAll
  static void startToolkit() throws Exception {
    Fx.start();
  }

  @BeforeEach
  void openFirst() throws Exception {
    first = Fx.call(() -> {
      var view = open();
      view.newTab();
      return view;
    });
    awaitSessions(1);
  }

  @AfterEach
  void closeAll() throws Exception {
    run(() -> List.copyOf(windows).forEach(window -> window.stage().close()));
    for (var session : sessions) {
      assertTrue(Fx.waitUntil(() -> !alive(session), 15_000), "session leaked");
    }
  }

  @Override
  public List<Destination> others(WorkspaceView current) {
    return windows.stream().filter(window -> window.view() != current)
        .map(window -> new Destination(window.view().title(), window.view())).toList();
  }

  @Override
  public WorkspaceView open() {
    var stage = new Stage();
    var input = new IsolatedInput(stage);
    var view = new WorkspaceView(this::openShell, Appearance.defaults(), _ -> true, stage::close);
    view.setWindows(this);
    var window = new Open(stage, view, input);
    // Side by side, so that a point of the screen is on one window only.
    stage.setX(WINDOW_GAP + windows.size() * (WINDOW_WIDTH + WINDOW_GAP));
    stage.setY(WINDOW_GAP);
    windows.add(window);
    stage.setTitle("Tessilla UI test");
    stage.setScene(new Themes().install(new Scene(view, WINDOW_WIDTH, 500)));
    stage.setOnHidden(_ -> {
      windows.remove(window);
      view.close();
    });
    stage.show();
    return view;
  }

  @Override
  public void show(WorkspaceView workspace) {
  }

  @Test
  void panesMoveBetweenWindowsWithTheirSessions() throws Exception {
    run(() -> first.split(focused(first), Side.RIGHT));
    awaitSessions(2);
    var panes = Fx.call(() -> first.workspace().panes().toList());
    var moved = panes.get(1);
    long pid = sessions.get(1).pid();
    type(first, moved, "echo BEFORE'E'ND");
    awaitText(first, moved, "BEFOREEND");

    run(() -> first.movePaneToNewWindow(moved));
    assertEquals(2, windows.size());
    var second = windows.get(1).view();
    checkMoved(first, second, moved, pid, 0);
    // Keeps the second window open when the pane leaves it.
    run(second::newTab);
    awaitSessions(3);
    for (int step = 1; step <= 6; step++) {
      var from = step % 2 == 1 ? second : first;
      var to = step % 2 == 1 ? first : second;
      choose(() -> from.paneMenu(moved).getItems(), "Sposta nella finestra", Fx.call(to::title));
      checkMoved(from, to, moved, pid, step);
    }
  }

  private void checkMoved(WorkspaceView from, WorkspaceView to, PaneId pane, long pid, int step) throws Exception {
    int opened = sessions.size();
    assertEquals(List.of(pane), Fx.call(() -> to.workspace().selectedTab().orElseThrow().root().panes().toList()));
    assertFalse(Fx.call(() -> from.workspace().panes().toList().contains(pane)));
    assertEquals(pid, sessions.get(1).pid());
    assertTrue(alive(sessions.get(1)));
    assertTrue(Fx.call(() -> Focus.isInside(to.frame(pane))), "focus lost");
    assertTrue(Fx.waitUntil(() -> Fx.get(() -> sessions.get(1).size().equals(
        to.frame(pane).terminal().view().getTerminalSize())), 15_000), "PTY not resized");
    type(to, pane, "echo STEP" + step + "'E'ND");
    awaitText(to, pane, "STEP" + step + "END");
    assertEquals(1, count(to, pane, "BEFOREEND"), "content lost");
    var image = Fx.snapshot(Fx.call(() -> to.frame(pane).terminal().view()));
    assertTrue(Fx.drawnPixels(image) > 500, "the view is blank");
    Fx.save(image, "windows-move-" + step);
    assertEquals(opened, sessions.size(), "a session was opened");
  }

  @Test
  void theLastPaneCanLeaveAndItsWindowCloses() throws Exception {
    var pane = Fx.call(() -> focused(first));
    var second = Fx.call(() -> {
      // Moving everything to a new window would change nothing.
      first.movePaneToNewWindow(pane);
      first.moveTabToNewWindow(first.workspace().tabOf(pane).id());
      assertEquals(1, windows.size());
      var view = open();
      view.newTab();
      return view;
    });
    awaitSessions(2);
    var stale = Fx.call(() -> second.paneMenu(focused(second)).getItems());
    choose(() -> first.paneMenu(pane).getItems(), "Sposta nella finestra", Fx.call(second::title));
    assertEquals(1, windows.size());
    assertTrue(sessions.stream().allMatch(MultipleWindowsTest::alive));
    assertEquals(2, Fx.call(() -> second.workspace().tabs().size()));
    type(second, pane, "echo MOVED'E'ND");
    awaitText(second, pane, "MOVEDEND");

    // A menu opened earlier still offers the closed window, but it must not lose the pane.
    run(() -> {
      var menu = (Menu) stale.stream().filter(item -> "Sposta nella finestra".equals(item.getText()))
          .findFirst().orElseThrow();
      menu.getItems().getLast().fire();
    });
    assertEquals(2, Fx.call(() -> second.workspace().tabs().size()));
    assertTrue(sessions.stream().allMatch(MultipleWindowsTest::alive));

    // The button of the ended session must act on the new window.
    type(second, pane, "exit 0");
    assertTrue(Fx.waitUntil(() -> Fx.get(() -> second.frame(pane).lookup(".session-ended") != null), 15_000));
    run(() -> second.frame(pane).lookupAll(".session-ended .button").stream()
        .map(Button.class::cast).filter(button -> "Chiudi".equals(button.getAccessibleText()))
        .findFirst().orElseThrow().fire());
    assertEquals(1, Fx.call(() -> second.workspace().tabs().size()));
  }

  @Test
  void tabsMoveWithTheirNameAndArrangement() throws Exception {
    run(() -> first.split(focused(first), Side.RIGHT));
    run(() -> first.split(focused(first), Side.BOTTOM));
    run(first::newTab);
    awaitSessions(4);
    var before = Fx.call(() -> {
      var tab = first.workspace().tabs().getFirst();
      first.apply(first.workspace().select(tab.id()).rename(tab.id(), "web_server").toggleMaximized(tab.focused()));
      return first.workspace().tab(tab.id());
    });
    assertTrue(before.maximized());

    choose(() -> first.tabMenu(before.id()).getItems(), "Sposta nella finestra", "Nuova finestra");
    assertEquals(2, windows.size());
    var second = windows.get(1).view();
    assertEquals(List.of(before), Fx.call(() -> second.workspace().tabs()));
    assertEquals("web_server (3)", Fx.call(second::title));
    assertEquals(1, Fx.call(() -> first.workspace().tabs().size()));
    assertEquals(4, sessions.size());

    // Both windows can go on creating panes: their IDs must never be the same.
    run(() -> second.split(focused(second), Side.RIGHT));
    run(() -> first.split(focused(first), Side.RIGHT));
    awaitSessions(6);
    assertEquals(6, Fx.call(() -> windows.stream().flatMap(window -> window.view().workspace().panes())
        .distinct().count()).intValue());

    // Closing one window ends only its own sessions.
    run(() -> windows.getFirst().stage().close());
    assertTrue(Fx.waitUntil(() -> sessions.stream().filter(MultipleWindowsTest::alive).count() == 4, 15_000));
    var pane = before.focused();
    type(second, pane, "echo ALIVE'E'ND");
    awaitText(second, pane, "ALIVEEND");
  }

  @Test
  void aTabDroppedOutsideTheWindowsOpensANewOne() throws Exception {
    run(first::newTab);
    awaitSessions(2);
    var tab = Fx.call(() -> first.workspace().tabs().getFirst());
    var outside = Fx.call(() -> {
      var window = first.getScene().getWindow();
      return new Point2D(window.getX() + window.getWidth() + 100, window.getY() + 100);
    });

    dragTab(first, tab.id(), outside);

    assertEquals(2, windows.size());
    var second = windows.get(1).view();
    assertEquals(List.of(tab), Fx.call(() -> second.workspace().tabs()));
    assertEquals(1, Fx.call(() -> first.workspace().tabs().size()));
    assertTrue(Fx.call(() -> second.isOnWindow(outside.getX(), outside.getY())), "not opened where dropped");
    assertEquals(2, sessions.size());
    type(second, tab.focused(), "echo DROPPED'E'ND");
    awaitText(second, tab.focused(), "DROPPEDEND");

    // The only tab of a window has nowhere new to go.
    var last = Fx.call(() -> first.workspace().tabs().getFirst().id());
    var further = Fx.call(() -> {
      var window = second.getScene().getWindow();
      return new Point2D(window.getX() + window.getWidth() + 100, window.getY() + 300);
    });
    dragTab(first, last, further);
    assertEquals(2, windows.size());
    assertEquals(1, Fx.call(() -> first.workspace().tabs().size()));
  }

  @Test
  void aTabDraggedOutsideTheWindowsShowsItsGhost() throws Exception {
    run(first::newTab);
    awaitSessions(2);
    var tab = Fx.call(() -> first.workspace().tabs().getFirst().id());
    var header = Fx.call(() -> header(first, tab));
    var start = Fx.call(() -> center(header));
    var outside = Fx.call(() -> {
      var window = first.getScene().getWindow();
      return new Point2D(window.getX() + window.getWidth() + 300, window.getY() + 100);
    });
    mouse(first, header, MouseEvent.MOUSE_PRESSED, start);
    mouse(first, header, MouseEvent.MOUSE_DRAGGED, start.add(10, 10));
    assertTrue(Fx.call(MultipleWindowsTest::ghosts).isEmpty(), "a ghost inside the window");
    mouse(first, header, MouseEvent.MOUSE_DRAGGED, outside);
    var shown = Fx.call(MultipleWindowsTest::ghosts);
    // The rectangle and the title, one at each side of the pointer.
    assertEquals(2, shown.size());
    var title = Fx.call(() -> header.lookupAll(".label").stream().map(node -> ((Label) node).getText())
        .filter(text -> !text.isEmpty()).findFirst().orElseThrow());
    assertTrue(Fx.call(() -> shown.stream().anyMatch(ghost -> ghost.getScene().getRoot().lookupAll(".label")
        .stream().anyMatch(node -> ((Label) node).getText().equals(title)))), "no title: " + title);
    // None of them under the pointer, where it could take the release.
    assertTrue(Fx.call(() -> shown.stream().noneMatch(ghost -> outside.getX() >= ghost.getX()
        && outside.getX() < ghost.getX() + ghost.getWidth()
        && outside.getY() >= ghost.getY() && outside.getY() < ghost.getY() + ghost.getHeight())),
        "a ghost under the pointer");
    mouse(first, header, MouseEvent.MOUSE_DRAGGED, start.add(10, 10));
    assertTrue(Fx.call(MultipleWindowsTest::ghosts).isEmpty(), "a ghost back inside the window");
    mouse(first, header, MouseEvent.MOUSE_DRAGGED, outside);
    mouse(first, header, MouseEvent.MOUSE_RELEASED, outside);
    assertTrue(Fx.call(MultipleWindowsTest::ghosts).isEmpty(), "a ghost after the drop");

    // The only tab of a window has nowhere new to go, so nothing follows the pointer.
    var last = Fx.call(() -> first.workspace().tabs().getFirst().id());
    var lastHeader = Fx.call(() -> header(first, last));
    var lastStart = Fx.call(() -> center(lastHeader));
    var far = Fx.call(() -> {
      var window = windows.get(1).view().getScene().getWindow();
      return new Point2D(window.getX() + window.getWidth() + 300, window.getY() + 300);
    });
    mouse(first, lastHeader, MouseEvent.MOUSE_PRESSED, lastStart);
    mouse(first, lastHeader, MouseEvent.MOUSE_DRAGGED, lastStart.add(10, 10));
    mouse(first, lastHeader, MouseEvent.MOUSE_DRAGGED, far);
    assertTrue(Fx.call(MultipleWindowsTest::ghosts).isEmpty(), "a ghost for the only tab");
    mouse(first, lastHeader, MouseEvent.MOUSE_RELEASED, far);
  }

  private static List<javafx.stage.Window> ghosts() {
    return javafx.stage.Window.getWindows().stream()
        .filter(window -> window instanceof javafx.stage.Popup && window.isShowing())
        .toList();
  }

  @Test
  void aTabDroppedOnAnotherWindowGoesWhereItWasDropped() throws Exception {
    run(first::newTab);
    var second = Fx.call(() -> {
      var view = open();
      view.newTab();
      view.newTab();
      return view;
    });
    awaitSessions(4);
    var tab = Fx.call(() -> first.workspace().tabs().getFirst());
    var target = Fx.call(() -> second.workspace().tabs().stream().map(TabState::id).toList());
    // On the right half of the first tab, so in the gap after it.
    var point = Fx.call(() -> {
      var header = header(second, target.getFirst());
      var bounds = header.getLayoutBounds();
      return header.localToScreen(bounds.getWidth() * 0.8, bounds.getHeight() / 2);
    });

    var header = Fx.call(() -> header(first, tab.id()));
    var start = Fx.call(() -> center(header));
    mouse(first, header, MouseEvent.MOUSE_PRESSED, start);
    mouse(first, header, MouseEvent.MOUSE_DRAGGED, start.add(10, 10));
    mouse(first, header, MouseEvent.MOUSE_DRAGGED, point);
    assertTrue(Fx.call(() -> second.tabBar().isGapShown()), "no hint where it goes");
    var marker = Fx.call(() -> {
      var node = second.tabBar().lookup(".tab-gap-marker");
      return node.localToScreen(node.getLayoutBounds());
    });
    var gapStart = Fx.call(() -> {
      var node = header(second, target.getFirst());
      return node.localToScreen(node.getLayoutBounds()).getMaxX();
    });
    var gapEnd = Fx.call(() -> {
      var node = header(second, target.get(1));
      return node.localToScreen(node.getLayoutBounds()).getMinX();
    });
    double markerCenter = marker.getCenterX();
    assertTrue(markerCenter >= gapStart - 1 && markerCenter <= gapEnd + 1,
        "the hint is not between the tabs: " + markerCenter + " not in " + gapStart + ".." + gapEnd);
    mouse(first, header, MouseEvent.MOUSE_RELEASED, point);

    assertEquals(2, windows.size());
    assertEquals(List.of(target.getFirst(), tab.id(), target.get(1)),
        Fx.call(() -> second.workspace().tabs().stream().map(TabState::id).toList()));
    assertEquals(Optional.of(tab.id()), Fx.call(() -> second.workspace().selected()));
    assertEquals(1, Fx.call(() -> first.workspace().tabs().size()));
    assertFalse(Fx.call(() -> second.tabBar().lookupAll(".tab-header").stream()
        .anyMatch(node -> !node.getPseudoClassStates().stream()
            .filter(state -> state.getPseudoClassName().startsWith("gap")).toList().isEmpty())), "hint left");
    type(second, tab.focused(), "echo MOVED'E'ND");
    awaitText(second, tab.focused(), "MOVEDEND");
  }

  @Test
  void aTabDroppedOnAPaneOfAnotherWindowGoesBesideIt() throws Exception {
    run(first::newTab);
    var second = Fx.call(() -> {
      var view = open();
      view.newTab();
      return view;
    });
    awaitSessions(3);
    var tab = Fx.call(() -> first.workspace().tabs().getFirst());
    var pane = Fx.call(() -> focused(second));
    // Near the right edge of the pane, as in the same window.
    var point = Fx.call(() -> {
      var frame = second.frame(pane);
      var bounds = frame.getLayoutBounds();
      return frame.localToScreen(bounds.getWidth() * 0.9, bounds.getHeight() / 2);
    });

    var header = Fx.call(() -> header(first, tab.id()));
    var start = Fx.call(() -> center(header));
    mouse(first, header, MouseEvent.MOUSE_PRESSED, start);
    mouse(first, header, MouseEvent.MOUSE_DRAGGED, start.add(10, 10));
    mouse(first, header, MouseEvent.MOUSE_DRAGGED, point);
    assertTrue(Fx.call(() -> second.lookup(".drop-preview").isVisible()), "no hint where it goes");
    mouse(first, header, MouseEvent.MOUSE_RELEASED, point);

    assertFalse(Fx.call(() -> second.lookup(".drop-preview").isVisible()), "hint left");
    assertEquals(1, Fx.call(() -> second.workspace().tabs().size()));
    assertEquals(List.of(pane, tab.focused()),
        Fx.call(() -> second.workspace().selectedTab().orElseThrow().root().panes().toList()));
    assertEquals(1, Fx.call(() -> first.workspace().tabs().size()));
    type(second, tab.focused(), "echo BESIDE'E'ND");
    awaitText(second, tab.focused(), "BESIDEEND");
  }

  // --- Helpers ---

  private static Node header(WorkspaceView view, TabId tab) {
    return view.tabBar().lookupAll(".tab-header").stream()
        .filter(node -> ((TabBar.Header) node).tabId().equals(tab)).findFirst().orElseThrow();
  }

  private static Point2D center(Node node) {
    var bounds = node.getLayoutBounds();
    return node.localToScreen(bounds.getCenterX(), bounds.getCenterY());
  }

  private void dragTab(WorkspaceView view, TabId tab, Point2D screen) throws Exception {
    var header = Fx.call(() -> header(view, tab));
    var start = Fx.call(() -> center(header));
    mouse(view, header, MouseEvent.MOUSE_PRESSED, start);
    mouse(view, header, MouseEvent.MOUSE_DRAGGED, start.add(10, 10));
    mouse(view, header, MouseEvent.MOUSE_DRAGGED, screen);
    mouse(view, header, MouseEvent.MOUSE_RELEASED, screen);
  }

  /**
   * Sends a mouse event at a point of the screen, as the window where the drag began gets it.
   */
  private void mouse(WorkspaceView view, Node node, EventType<MouseEvent> type, Point2D screen) throws Exception {
    run(() -> {
      var scene = view.getScene();
      double sceneX = screen.getX() - scene.getWindow().getX() - scene.getX();
      double sceneY = screen.getY() - scene.getWindow().getY() - scene.getY();
      boolean down = type != MouseEvent.MOUSE_RELEASED;
      var input = windows.stream().filter(window -> window.view() == view).findFirst().orElseThrow().input();
      input.send(node, new MouseEvent(type, sceneX, sceneY, screen.getX(), screen.getY(), MouseButton.PRIMARY,
          1, false, false, false, false, down, false, false, false, false, false, null));
    });
  }

  private TerminalSession openShell(int columns, int rows, Object prompts) throws IOException {
    var session = LocalTerminal.open(TestShell.COMMAND, columns, rows);
    sessions.add(session);
    return session;
  }

  private static PaneId focused(WorkspaceView view) {
    return view.workspace().selectedTab().orElseThrow().focused();
  }

  private void awaitSessions(int count) throws Exception {
    assertTrue(Fx.waitUntil(() -> sessions.size() == count, 15_000), "sessions: " + sessions.size());
  }

  private static void type(WorkspaceView view, PaneId pane, String command) throws Exception {
    assertTrue(Fx.waitUntil(() -> Fx.get(() -> view.frame(pane).terminal().view().sendText(command + "\r")), 15_000));
  }

  private static int count(WorkspaceView view, PaneId pane, String text) {
    return Fx.get(() -> TerminalText.count(view.frame(pane).terminal().view(), text));
  }

  private static void awaitText(WorkspaceView view, PaneId pane, String text) throws Exception {
    assertTrue(Fx.waitUntil(() -> count(view, pane, text) == 1, 15_000), text + " not shown");
  }

  private static void choose(Callable<List<MenuItem>> items, String menu, String choice) throws Exception {
    run(() -> {
      var parent = (Menu) get(items, menu);
      var item = parent.getItems().stream().filter(candidate -> choice.equals(candidate.getText())).findFirst()
          .orElseThrow(() -> new AssertionError("No menu item " + choice));
      assertFalse(item.isDisable(), choice);
      item.fire();
    });
  }

  private static MenuItem get(Callable<List<MenuItem>> items, String text) {
    try {
      return items.call().stream().filter(item -> text.equals(item.getText())).findFirst().orElseThrow();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static boolean alive(LocalTerminal session) {
    return ProcessHandle.of(session.pid()).map(ProcessHandle::isAlive).orElse(false);
  }
}
