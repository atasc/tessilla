package app.tessilla.ui;

import app.tessilla.mcp.TerminalTools.Workspaces.Pane;
import app.tessilla.mcp.TerminalTools.Workspaces.Tab;
import app.tessilla.mcp.ToolException;
import app.tessilla.terminal.Appearance;
import app.tessilla.terminal.LocalTerminal;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.terminal.UserPrompts;
import app.tessilla.testing.Fx;
import app.tessilla.testing.TestShell;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What an assistant does with the tabs and the terminals, on the real interface. */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class AssistantTerminalsTest {

    private final List<LocalTerminal> sessions = new CopyOnWriteArrayList<>();
    private final Themes themes = new Themes();
    private WorkspaceView view;
    private Stage stage;
    private AssistantTerminals terminals;
    private int shown;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        Fx.call(() -> {
            view = new WorkspaceView(this::shell, Appearance.defaults(), _ -> true, () -> { });
            stage = new Stage();
            stage.setTitle("Tessilla UI test");
            stage.setScene(themes.install(new Scene(view, 900, 600)));
            stage.show();
            view.newTab();
            return null;
        });
        terminals = new AssistantTerminals(() -> List.of(view), () -> view, _ -> shown++);
        awaitSessions(1);
    }

    @AfterEach
    void close() throws Exception {
        Fx.call(() -> {
            view.close();
            stage.close();
            return null;
        });
        for (var session : sessions) {
            assertTrue(Fx.waitUntil(() -> !alive(session), 15_000), "session leaked");
        }
    }

    @Test
    void opensSplitsMovesAndClosesLikeTheUser() throws Exception {
        var first = terminals.tabs().getFirst();
        assertEquals(1, first.panes().size());
        var pane = first.panes().getFirst();
        assertTrue(pane.focused(), "the only terminal has the keyboard");
        assertFalse(pane.ended());

        // A second tab, and a terminal beside the first one.
        var opened = terminals.openTab(this::shell);
        awaitSessions(2);
        assertEquals(1, shown, "the window must come to the front");
        assertEquals(2, terminals.tabs().size());
        var beside = terminals.split(pane.id(), "below", this::shell);
        awaitSessions(3);
        assertEquals(first.id(), beside.tab(), "the split stays in the tab of the terminal");
        assertEquals(List.of(pane.id(), beside.id()),
                tab(first.id()).panes().stream().map(p -> p.id()).toList());

        // The assistant types in a terminal and reads what it answered.
        terminals.write(pane.id(), "echo ciao-assistente", true);
        assertTrue(Fx.waitUntil(() -> read(pane.id()).contains("ciao-assistente\n"), 10_000),
                () -> "read: " + read(pane.id()));
        assertFalse(read(beside.id()).contains("ciao-assistente"), "only that terminal was typed in");

        // Names, focus and moves.
        terminals.renameTab(first.id(), "lavoro");
        assertEquals("lavoro", tab(first.id()).name());
        terminals.focus(opened.id());
        assertTrue(tab(opened.tab()).shown());
        terminals.focus(pane.id());
        assertTrue(tab(first.id()).shown() && pane(pane.id()).focused());
        terminals.move(beside.id(), "new_tab");
        assertEquals(3, terminals.tabs().size());
        assertEquals(1, tab(first.id()).panes().size());
        terminals.move(beside.id(), first.id());
        assertEquals(2, tab(first.id()).panes().size());

        // Closing leaves the sessions of the others alone.
        terminals.closePane(beside.id());
        assertTrue(Fx.waitUntil(() -> tab(first.id()).panes().size() == 1, 15_000));
        terminals.closeTab(opened.tab());
        assertEquals(1, terminals.tabs().size());
        assertTrue(Fx.waitUntil(() -> sessions.stream().filter(AssistantTerminalsTest::alive).count() == 1, 15_000));
    }

    @Test
    void saysWhatItCannotFind() throws Exception {
        var pane = terminals.tabs().getFirst().panes().getFirst();
        assertTrue(assertThrows(ToolException.class, () -> terminals.read("999", 10))
                .getMessage().contains("no terminal 999"));
        assertTrue(assertThrows(ToolException.class, () -> terminals.closeTab("999"))
                .getMessage().contains("no tab 999"));
        assertTrue(assertThrows(ToolException.class, () -> terminals.split(pane.id(), "sideways", this::shell))
                .getMessage().contains("side"));
        assertTrue(assertThrows(ToolException.class, () -> terminals.move(pane.id(), "999"))
                .getMessage().contains("no tab 999"));
    }

    @Test
    void readsOnlyTheLastLines() {
        var text = String.join("\n", "uno", "due", "tre", "quattro");
        assertEquals("tre\nquattro", AssistantTerminals.lastLines(text, 2));
        assertEquals(text, AssistantTerminals.lastLines(text, 10));
    }

    private String read(String pane) {
        try {
            return terminals.read(pane, 100);
        } catch (ToolException e) {
            throw new AssertionError(e);
        }
    }

    private Tab tab(String id) {
        try {
            return terminals.tabs().stream().filter(tab -> tab.id().equals(id)).findFirst().orElseThrow();
        } catch (ToolException e) {
            throw new AssertionError(e);
        }
    }

    private Pane pane(String id) {
        try {
            return terminals.tabs().stream().flatMap(tab -> tab.panes().stream())
                    .filter(pane -> pane.id().equals(id)).findFirst().orElseThrow();
        } catch (ToolException e) {
            throw new AssertionError(e);
        }
    }

    private TerminalSession shell(int columns, int rows, UserPrompts prompts)
            throws IOException {
        var session = LocalTerminal.open(TestShell.COMMAND, columns, rows);
        sessions.add(session);
        return session;
    }

    private static boolean alive(LocalTerminal session) {
        return ProcessHandle.of(session.pid()).map(ProcessHandle::isAlive).orElse(false);
    }

    private void awaitSessions(int count) throws Exception {
        assertTrue(Fx.waitUntil(() -> sessions.size() == count, 15_000), "sessions: " + sessions.size());
    }
}
