package app.tessilla.assistant;

import app.tessilla.plugin.api.AppWindow;
import javafx.scene.Scene;
import javafx.scene.layout.Region;
import javafx.stage.Stage;

import java.util.function.UnaryOperator;

import static app.tessilla.assistant.Strings.tr;

/**
 * Where the conversation of a main window is: beside its tabs, or in a window of its own that the
 * user can move anywhere. Use it on the JavaFX thread only.
 */
final class PanelPlace {

  private static final double WIDTH = 460;
  private static final double MIN_HEIGHT = 400;

  private final AppWindow window;
  private final ClaudePane pane;
  private final UnaryOperator<Scene> style;
  /**
   * The window of its own, also when hidden, or null beside the tabs.
   */
  private Stage own;

  /**
   * @param style gives a scene the theme of Tessilla
   */
  PanelPlace(AppWindow window, ClaudePane pane, UnaryOperator<Scene> style) {
    this.window = window;
    this.pane = pane;
    this.style = style;
    pane.setOnMoveWindow(this::move);
    pane.showInWindow(false);
  }

  ClaudePane pane() {
    return pane;
  }

  /**
   * The window of its own, if the conversation is in one.
   */
  Stage ownWindow() {
    return own;
  }

  /**
   * Shows the conversation, or moves the keyboard to it. When the keyboard is already there, hides
   * it: the conversation goes on, and comes back.
   */
  void toggle() {
    if (own != null) {
      if (own.isShowing() && own.isFocused() && pane.isFocusWithin()) {
        own.hide();
      } else {
        own.show();
        own.toFront();
        own.requestFocus();
        pane.focusInput();
      }
    } else if (window.sidePanel().filter(shown -> shown == pane).isPresent() && pane.isFocusWithin()) {
      window.setSidePanel(null);
    } else {
      window.setSidePanel(pane);
      pane.focusInput();
    }
  }

  /**
   * Hides the conversation where it is.
   */
  void hide() {
    if (own != null) {
      own.hide();
    } else {
      window.setSidePanel(null);
    }
  }

  /**
   * Moves the conversation to a window of its own, at the right of the main one, or back beside
   * the tabs.
   */
  void move() {
    if (own != null) {
      own.close();
      // The pane can have one parent only.
      own.getScene().setRoot(new Region());
      own = null;
      window.setSidePanel(pane);
      pane.showInWindow(false);
      pane.focusInput();
      return;
    }
    var main = window.stage();
    double width = pane.getWidth() > 0 ? pane.getWidth() : WIDTH;
    window.setSidePanel(null);
    own = new Stage();
    own.setTitle(tr("claudePane.windowTitle"));
    own.getIcons().setAll(main.getIcons());
    own.setScene(style.apply(new Scene(pane, width, Math.max(main.getHeight(), MIN_HEIGHT))));
    own.setX(main.getX() + main.getWidth() - width);
    own.setY(main.getY());
    // Closed with the button of its frame, it only hides, as with the button of the panel.
    pane.showInWindow(true);
    own.show();
    pane.focusInput();
  }

  /**
   * The main window closed.
   */
  void close() {
    if (own != null) {
      own.close();
      own = null;
    }
    pane.close();
  }
}
