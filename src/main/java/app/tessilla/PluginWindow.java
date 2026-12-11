package app.tessilla;

import app.tessilla.plugin.ProgramSessions;
import app.tessilla.plugin.StoreSessions;
import app.tessilla.plugin.api.AppWindow;
import app.tessilla.plugin.api.FileStore;
import app.tessilla.plugin.api.Program;
import app.tessilla.plugin.api.Registration;
import app.tessilla.ui.WorkspaceView;
import javafx.scene.Node;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A main window, as plugins see it.
 */
final class PluginWindow implements AppWindow {

  private static final Logger LOG = LoggerFactory.getLogger(PluginWindow.class);

  private final Stage stage;
  private final WorkspaceView workspace;
  private final List<Runnable> onClose = new ArrayList<>();

  PluginWindow(Stage stage, WorkspaceView workspace) {
    this.stage = stage;
    this.workspace = workspace;
  }

  @Override
  public Stage stage() {
    return stage;
  }

  @Override
  public Optional<Node> sidePanel() {
    return workspace.sidePanel();
  }

  @Override
  public void setSidePanel(Node panel) {
    workspace.setSidePanel(panel);
  }

  @Override
  public Optional<String> focusedTitle() {
    return workspace.focusedTitle();
  }

  @Override
  public Tab openTab(Program program) {
    var tab = workspace.openTab(ProgramSessions.of(program));
    // Opened from a button of the plugin, often in the side panel: what the user types goes to the program.
    workspace.focusTab(tab);
    return () -> workspace.dropTab(tab);
  }

  @Override
  public Tab openFiles(FileStore store) {
    var tab = workspace.openTab(StoreSessions.of(store));
    workspace.focusTab(tab);
    return () -> workspace.dropTab(tab);
  }

  @Override
  public Registration onClose(Runnable action) {
    onClose.add(action);
    return () -> onClose.remove(action);
  }

  /**
   * The window closed: a plugin that fails here does not stop the others.
   */
  void closed() {
    for (var action : List.copyOf(onClose)) {
      try {
        action.run();
      } catch (RuntimeException e) {
        LOG.warn("A plugin failed while a window closed", e);
      }
    }
    onClose.clear();
  }
}
