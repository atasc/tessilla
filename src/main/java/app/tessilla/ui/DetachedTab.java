package app.tessilla.ui;

import app.tessilla.layout.PaneId;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.workspace.TabState;

import java.util.Map;

/**
 * A tab taken out of a window, with its sessions still running. It must be given to another window.
 */
record DetachedTab(TabState tab, Map<PaneId, Pane> panes) {

  record Pane(TerminalSession.Factory factory, TerminalPane terminal) {
  }
}
