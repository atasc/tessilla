package app.tessera.ui;

import app.tessera.layout.PaneId;
import app.tessera.terminal.TerminalSession;
import app.tessera.workspace.TabState;

import java.util.Map;

/** A tab taken out of a window, with its sessions still running. It must be given to another window. */
record DetachedTab(TabState tab, Map<PaneId, Pane> panes) {

    record Pane(TerminalSession.Factory factory, TerminalPane terminal) {
    }
}
