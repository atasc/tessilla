package app.tessilla.ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.stage.Popup;

/**
 * What follows the pointer when a pane or a tab is dragged out of the windows of Tessilla, where
 * the release opens a new window: a translucent rectangle, as other applications show, and the
 * title of what is dragged. Without it, outside the window only the pointer moved.
 *
 * <p>The drag uses plain mouse events, so the desktop shows no image of its own. A popup does not
 * take the focus; while the button is down JavaFX holds the pointer, so the events keep reaching
 * the node where the drag began also over the popup.
 */
final class DragGhost {

  private static final double WIDTH = 128;
  private static final double HEIGHT = 112;
  /**
   * From the pointer to the rectangle, on its left, and to the title, on its right.
   */
  private static final double GAP = 8;
  private static final double LEFT = WIDTH + GAP;
  private static final double TITLE_WIDTH = 220;

  private final Popup popup = new Popup();
  private final Label title = new Label();
  private final Region box = new Region();

  DragGhost() {
    box.setStyle("-fx-background-color: rgba(220, 232, 255, 0.28);"
        + "-fx-border-color: rgba(255, 255, 255, 0.65); -fx-border-width: 1;"
        + "-fx-background-radius: 10; -fx-border-radius: 10;");
    box.setPrefSize(WIDTH, HEIGHT);
    box.resizeRelocate(0, 0, WIDTH, HEIGHT);
    title.setStyle("-fx-background-color: rgba(38, 38, 42, 0.92); -fx-text-fill: #f2f2f2;"
        + "-fx-background-radius: 6; -fx-font-size: 12px;");
    title.setPadding(new Insets(4, 9, 4, 9));
    title.setMaxWidth(TITLE_WIDTH);
    var titleBox = new StackPane(title);
    titleBox.setAlignment(Pos.CENTER_LEFT);
    titleBox.setPrefSize(TITLE_WIDTH, HEIGHT);
    titleBox.resizeRelocate(LEFT + GAP, 0, TITLE_WIDTH, HEIGHT);
    var content = new Pane(box, titleBox);
    content.setPrefSize(LEFT + GAP + TITLE_WIDTH, HEIGHT);
    content.setMouseTransparent(true);
    popup.getContent().add(content);
    popup.setAutoFix(false);
    popup.setAutoHide(false);
    popup.setConsumeAutoHidingEvents(false);
  }

  /**
   * Shows the ghost at this point of the screen, or moves it there.
   */
  void show(Node owner, String text, double screenX, double screenY) {
    title.setText(text);
    title.setVisible(!text.isBlank());
    double x = screenX - LEFT;
    double y = screenY - HEIGHT / 2;
    if (popup.isShowing()) {
      popup.setX(x);
      popup.setY(y);
    } else if (owner.getScene() != null && owner.getScene().getWindow() != null) {
      popup.show(owner.getScene().getWindow(), x, y);
    }
  }

  void hide() {
    popup.hide();
  }
}
