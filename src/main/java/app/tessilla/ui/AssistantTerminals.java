package app.tessilla.ui;

import app.tessilla.layout.PaneId;
import app.tessilla.layout.Side;
import app.tessilla.mcp.TerminalTools;
import app.tessilla.mcp.ToolException;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.workspace.TabId;
import app.tessilla.workspace.TabState;
import javafx.application.Platform;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Lets an assistant do with the tabs and the terminals what the user does with them. The tools are
 * called on the threads of the server, while the windows belong to JavaFX: every call is handed to
 * the JavaFX thread and waited for. The wait is long because closing can ask the user.
 */
public final class AssistantTerminals implements TerminalTools.Workspaces {

    private static final long TIMEOUT_SECONDS = 180;

    private final Supplier<List<WorkspaceView>> windows;
    private final Supplier<WorkspaceView> current;
    private final Consumer<WorkspaceView> show;

    /**
     * @param windows the open windows, in the order in which they were opened
     * @param current where a new tab goes: the window the user used last
     * @param show    brings a window to the front, before the user looks at it
     */
    public AssistantTerminals(Supplier<List<WorkspaceView>> windows, Supplier<WorkspaceView> current,
                              Consumer<WorkspaceView> show) {
        this.windows = windows;
        this.current = current;
        this.show = show;
    }

    @Override
    public List<Tab> tabs() throws ToolException {
        return onJavaFx(() -> {
            var tabs = new ArrayList<Tab>();
            var views = windows.get();
            for (int index = 0; index < views.size(); index++) {
                var view = views.get(index);
                int window = index + 1;
                for (var tab : view.workspace().tabs()) {
                    boolean shown = view.workspace().selected().equals(Optional.of(tab.id()));
                    tabs.add(new Tab(id(tab.id()), window, tab.name(), shown, panesOf(view, tab, window, shown)));
                }
            }
            return tabs;
        });
    }

    @Override
    public Pane openTab(TerminalSession.Factory factory) throws ToolException {
        return onJavaFx(() -> {
            var view = current.get();
            show.accept(view);
            var tab = view.openTab(factory);
            return paneOf(view, view.workspace().tab(tab).focused());
        });
    }

    @Override
    public Pane split(String pane, String side, TerminalSession.Factory factory) throws ToolException {
        return onJavaFx(() -> {
            var view = viewOf(pane);
            var added = view.split(paneId(view, pane), side(side), factory);
            return paneOf(view, added);
        });
    }

    @Override
    public void focus(String pane) throws ToolException {
        onJavaFx(() -> {
            var view = viewOf(pane);
            show.accept(view);
            view.focusPane(paneId(view, pane));
            return null;
        });
    }

    @Override
    public void closePane(String pane) throws ToolException {
        onJavaFx(() -> {
            var view = viewOf(pane);
            view.closePane(paneId(view, pane));
            return null;
        });
    }

    @Override
    public void closeTab(String tab) throws ToolException {
        onJavaFx(() -> {
            var view = viewOfTab(tab);
            view.closeTab(tabId(view, tab));
            return null;
        });
    }

    @Override
    public void move(String pane, String where) throws ToolException {
        onJavaFx(() -> {
            var view = viewOf(pane);
            var moved = paneId(view, pane);
            switch (where) {
                case "new_tab" -> view.moveToNewTab(moved);
                case "new_window" -> view.movePaneToNewWindow(moved);
                default -> {
                    var target = viewOfTab(where);
                    if (target != view) {
                        throw new ToolException("The tab " + where + " is in another window: move the "
                                + "terminal to a new window instead, or use a tab of its own window");
                    }
                    view.moveIntoTab(moved, tabId(view, where));
                }
            }
            return null;
        });
    }

    @Override
    public void renameTab(String tab, String name) throws ToolException {
        onJavaFx(() -> {
            var view = viewOfTab(tab);
            view.renameTab(tabId(view, tab), name);
            return null;
        });
    }

    @Override
    public String read(String pane, int lines) throws ToolException {
        return onJavaFx(() -> {
            var view = viewOf(pane);
            var text = view.frame(paneId(view, pane)).terminal().contents();
            return lastLines(text, lines);
        });
    }

    @Override
    public void write(String pane, String text, boolean enter) throws ToolException {
        onJavaFx(() -> {
            var view = viewOf(pane);
            if (!view.frame(paneId(view, pane)).terminal().type(text, enter)) {
                throw new ToolException("The terminal " + pane + " does not take text now: its session "
                        + "may have ended");
            }
            return null;
        });
    }

    /** The end of the text, which is what the user is looking at. */
    static String lastLines(String text, int lines) {
        var all = text.strip().lines().toList();
        return String.join("\n", all.subList(Math.max(0, all.size() - lines), all.size()));
    }

    private List<Pane> panesOf(WorkspaceView view, TabState tab, int window, boolean shown) {
        return tab.root().panes().map(pane -> {
            var terminal = view.frame(pane).terminal();
            return new Pane(id(pane), id(tab.id()), window, view.frame(pane).title(),
                    shown && tab.focused().equals(pane), terminal.busy(), terminal.sessionEnded());
        }).toList();
    }

    private Pane paneOf(WorkspaceView view, PaneId pane) {
        var tab = view.workspace().tabOf(pane);
        boolean shown = view.workspace().selected().equals(Optional.of(tab.id()));
        var terminal = view.frame(pane).terminal();
        return new Pane(id(pane), id(tab.id()), window(view), view.frame(pane).title(),
                shown && tab.focused().equals(pane), terminal.busy(), terminal.sessionEnded());
    }

    private int window(WorkspaceView view) {
        return windows.get().indexOf(view) + 1;
    }

    private static String id(PaneId pane) {
        return Long.toString(pane.value());
    }

    private static String id(TabId tab) {
        return Long.toString(tab.value());
    }

    /** The window that has that pane, or a failure that names what is open. */
    private WorkspaceView viewOf(String pane) throws ToolException {
        return windows.get().stream()
                .filter(view -> view.workspace().panes().anyMatch(open -> id(open).equals(pane)))
                .findFirst()
                .orElseThrow(() -> new ToolException("There is no terminal " + pane
                        + ": list_terminals shows the ones that are open"));
    }

    private WorkspaceView viewOfTab(String tab) throws ToolException {
        return windows.get().stream()
                .filter(view -> view.workspace().tabs().stream().anyMatch(open -> id(open.id()).equals(tab)))
                .findFirst()
                .orElseThrow(() -> new ToolException("There is no tab " + tab
                        + ": list_terminals shows the ones that are open"));
    }

    private static PaneId paneId(WorkspaceView view, String pane) throws ToolException {
        return view.workspace().panes().filter(open -> id(open).equals(pane)).findFirst()
                .orElseThrow(() -> new ToolException("There is no terminal " + pane));
    }

    private static TabId tabId(WorkspaceView view, String tab) throws ToolException {
        return view.workspace().tabs().stream().map(TabState::id).filter(open -> id(open).equals(tab))
                .findFirst().orElseThrow(() -> new ToolException("There is no tab " + tab));
    }

    private static Side side(String name) throws ToolException {
        return switch (name) {
            case "right" -> Side.RIGHT;
            case "left" -> Side.LEFT;
            case "above" -> Side.TOP;
            case "below" -> Side.BOTTOM;
            default -> throw new ToolException("The side must be right, left, above or below");
        };
    }

    /** Runs the action where the windows live, and waits for it. */
    private <T> T onJavaFx(Callable<T> action) throws ToolException {
        var answer = new CompletableFuture<T>();
        Platform.runLater(() -> {
            try {
                answer.complete(action.call());
            } catch (Throwable e) {
                answer.completeExceptionally(e);
            }
        });
        try {
            return answer.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException("Interrupted");
        } catch (TimeoutException e) {
            answer.cancel(false);
            throw new ToolException("Tessilla did not answer: it may be waiting for the user");
        } catch (ExecutionException e) {
            var cause = e.getCause();
            if (cause instanceof ToolException failure) {
                throw failure;
            }
            throw new ToolException(cause == null ? e.toString() : String.valueOf(cause.getMessage()));
        }
    }
}
