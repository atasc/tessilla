package app.tessilla.plugin.api;

import javafx.scene.Node;
import javafx.stage.Stage;

import java.util.Optional;

/**
 * One main window of Tessilla. Use it on the JavaFX thread only.
 */
public interface AppWindow {

  Stage stage();

  /**
   * The panel beside the tabs, if one is shown.
   */
  Optional<Node> sidePanel();

  /**
   * Shows a panel beside the tabs, in place of the one shown, or hides it with null. The first time,
   * it is as wide as its preferred width, up to half the window; then as the user left it. A panel
   * that is hidden is not closed: the plugin keeps it, and closes it in {@link #onClose}.
   */
  void setSidePanel(Node panel);

  /**
   * The title of the terminal the user is looking at, if any.
   */
  Optional<String> focusedTitle();

  /**
   * Opens a tab with a program, selects it and gives it the keyboard, even from the side panel.
   */
  Tab openTab(Program program);

  /**
   * Opens a tab with the files of a store beside the local ones, selects it and gives it the keyboard.
   *
   * @since 1.1
   */
  Tab openFiles(FileStore store);

  /**
   * Runs when the window closes, on the JavaFX thread.
   */
  Registration onClose(Runnable action);

  /**
   * A tab opened by a plugin.
   */
  interface Tab {

    /**
     * Closes the tab without asking, if it is still open.
     */
    void close();
  }
}
