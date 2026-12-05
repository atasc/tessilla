package app.tessera.ui;

import app.tessera.layout.PaneId;
import app.tessera.layout.Side;
import app.tessera.terminal.Appearance;
import app.tessera.terminal.LocalTerminal;
import app.tessera.terminal.TerminalSession;
import app.tessera.testing.Fx;
import app.tessera.testing.IsolatedInput;
import app.tessera.testing.TestShell;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Moves real shells between real windows. */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class MultipleWindowsTest implements Windows {

    private record Open(Stage stage, WorkspaceView view) {
    }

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
            assertTrue(Fx.waitUntil(() -> !alive(session), 5_000), "session leaked");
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
        new IsolatedInput(stage);
        var view = new WorkspaceView(this::openShell, Appearance.defaults(), _ -> true, stage::close);
        view.setWindows(this);
        var window = new Open(stage, view);
        windows.add(window);
        stage.setTitle("Tessera UI test");
        stage.setScene(new Themes().install(new Scene(view, 900, 600)));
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
        assertTrue(Fx.waitUntil(() -> get(() -> sessions.get(1).size().equals(
                to.frame(pane).terminal().view().getTerminalSize())), 5_000), "PTY not resized");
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
        assertTrue(Fx.waitUntil(() -> get(() -> second.frame(pane).lookup(".session-ended") != null), 5_000));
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
        assertTrue(Fx.waitUntil(() -> sessions.stream().filter(MultipleWindowsTest::alive).count() == 4, 5_000));
        var pane = before.focused();
        type(second, pane, "echo ALIVE'E'ND");
        awaitText(second, pane, "ALIVEEND");
    }

    // --- Helpers ---

    private TerminalSession openShell(int columns, int rows, Object prompts) throws IOException {
        var session = LocalTerminal.open(TestShell.COMMAND, columns, rows);
        sessions.add(session);
        return session;
    }

    private static PaneId focused(WorkspaceView view) {
        return view.workspace().selectedTab().orElseThrow().focused();
    }

    private void awaitSessions(int count) throws Exception {
        assertTrue(Fx.waitUntil(() -> sessions.size() == count, 5_000), "sessions: " + sessions.size());
    }

    private static void type(WorkspaceView view, PaneId pane, String command) throws Exception {
        assertTrue(Fx.waitUntil(() -> get(() -> view.frame(pane).terminal().view().sendText(command + "\r")), 5_000));
    }

    private static int count(WorkspaceView view, PaneId pane, String text) {
        return get(() -> TerminalText.count(view.frame(pane).terminal().view(), text));
    }

    private static void awaitText(WorkspaceView view, PaneId pane, String text) throws Exception {
        assertTrue(Fx.waitUntil(() -> count(view, pane, text) == 1, 5_000), text + " not shown");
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

    private static void run(Runnable action) throws Exception {
        Fx.call(() -> {
            action.run();
            return null;
        });
    }

    private static <T> T get(Callable<T> action) {
        try {
            return Fx.call(action);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean alive(LocalTerminal session) {
        return ProcessHandle.of(session.pid()).map(ProcessHandle::isAlive).orElse(false);
    }
}
