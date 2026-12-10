package app.tessilla.ui;

import java.util.List;

/**
 * The windows of the application. Use on the JavaFX thread only.
 */
public interface Windows {

  /**
   * A window where panes can be moved.
   */
  record Destination(String name, WorkspaceView workspace) {
  }

  /**
   * The windows other than the given one.
   */
  List<Destination> others(WorkspaceView current);

  /**
   * Shows a new window without tabs, which must receive one at once.
   */
  WorkspaceView open();

  /**
   * Brings a window to the front.
   */
  void show(WorkspaceView workspace);
}
