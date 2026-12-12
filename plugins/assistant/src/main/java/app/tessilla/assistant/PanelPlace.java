package app.tessilla.assistant;

import app.tessilla.plugin.api.AppWindow;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.layout.Region;
import javafx.stage.Screen;
import javafx.stage.Stage;

import java.util.function.UnaryOperator;

import static app.tessilla.assistant.Strings.tr;

/**
 * Where the conversation of a main window is: beside its tabs, or in a window of its own that the
 * user can move anywhere. Use it on the JavaFX thread only.
 */
final class PanelPlace {

  private static final double MIN_WIDTH = 420;
  private static final double MIN_HEIGHT = 400;
  /**
   * Wider than this, the lines of the answers are too long to read.
   */
  private static final double MAX_WIDTH = 1100;
  /**
   * The share of the main window left free around the conversation, on each side.
   */
  private static final double MARGIN = 0.08;

  private final AppWindow window;
  private final ClaudePane pane;
  private final UnaryOperator<Scene> style;
  /**
   * The window of its own, also when hidden, or null beside the tabs.
   */
  private Stage own;
  /**
   * Where the user left the window of its own, to open it there again.
   */
  private Rectangle2D bounds;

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
   * Moves the conversation to a window of its own, in the middle of the main one or where the user
   * left it, or back beside the tabs.
   */
  void move() {
    if (own != null) {
      bounds = new Rectangle2D(own.getX(), own.getY(), own.getWidth(), own.getHeight());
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
    var mainBounds = new Rectangle2D(main.getX(), main.getY(), main.getWidth(), main.getHeight());
    var screen = Screen.getScreensForRectangle(mainBounds).stream().findFirst().orElse(Screen.getPrimary());
    var place = bounds != null && screen.getVisualBounds().intersects(bounds) ? bounds
        : centered(mainBounds, screen.getVisualBounds());
    window.setSidePanel(null);
    own = new Stage();
    own.setTitle(tr("claudePane.windowTitle"));
    own.getIcons().setAll(main.getIcons());
    own.setScene(style.apply(new Scene(pane)));
    own.setWidth(place.getWidth());
    own.setHeight(place.getHeight());
    own.setX(place.getMinX());
    own.setY(place.getMinY());
    // Closed with the button of its frame, it only hides, as with the button of the panel.
    pane.showInWindow(true);
    own.show();
    pane.focusInput();
  }

  /**
   * The window of its own the first time: inside the main window, in the middle, with some of the
   * main window around it, and inside the screen.
   */
  static Rectangle2D centered(Rectangle2D main, Rectangle2D screen) {
    var area = main.getWidth() > 0 && main.getHeight() > 0 ? main : screen;
    double width = Math.min(MAX_WIDTH, area.getWidth() * (1 - 2 * MARGIN));
    double height = area.getHeight() * (1 - 2 * MARGIN);
    width = Math.min(Math.max(width, MIN_WIDTH), screen.getWidth());
    height = Math.min(Math.max(height, MIN_HEIGHT), screen.getHeight());
    double x = area.getMinX() + (area.getWidth() - width) / 2;
    double y = area.getMinY() + (area.getHeight() - height) / 2;
    x = Math.max(screen.getMinX(), Math.min(x, screen.getMaxX() - width));
    y = Math.max(screen.getMinY(), Math.min(y, screen.getMaxY() - height));
    return new Rectangle2D(x, y, width, height);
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
