package app.tessilla.ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Label;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.image.Image;
import javafx.scene.input.Dragboard;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Popup;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.kordamp.ikonli.javafx.FontIcon;

import static app.tessilla.i18n.Texts.tr;

/**
 * What follows the pointer when a pane or a tab is dragged out of the windows of Tessilla, where
 * the release opens a new window: a translucent rectangle, as other applications show, and the
 * title of what is dragged. Without it, outside the window only the pointer moved. Files dragged
 * from the lists show the same, as the image of their drag: see {@link #setDragView}.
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

  /**
   * The rectangle and the title are in two popups, at the two sides of the pointer: one window
   * under the pointer could take the release, when the window where the drag began does not hold
   * the pointer, as with the tabs in place of the title bar.
   */
  private final Popup boxPopup = popup(box());
  private final Label title = new Label();
  private final Popup titlePopup = popup(titleBox(title, null));

  private static Popup popup(Region content) {
    content.setMouseTransparent(true);
    var popup = new Popup();
    popup.getContent().add(content);
    popup.setAutoFix(false);
    popup.setAutoHide(false);
    popup.setConsumeAutoHidingEvents(false);
    return popup;
  }

  /**
   * For a drag of the system, such as one of files: the same rectangle and title as the image of
   * the drag, which the desktop moves with the pointer also over other applications.
   */
  static void setDragView(Dragboard dragboard, String text) {
    dragboard.setDragView(image(text, false), LEFT, HEIGHT / 2);
  }

  /**
   * Like {@link #setDragView}, for what can be dropped only in Tessilla, such as remote files:
   * under the title, a note says so. Outside its windows Tessilla knows nothing of the pointer,
   * so the note is always there.
   */
  static void setDragViewOnlyInside(Dragboard dragboard, String text) {
    dragboard.setDragView(image(text, true), LEFT, HEIGHT / 2);
  }

  static Image image(String text, boolean onlyInside) {
    var label = new Label(text);
    label.setVisible(!text.isBlank());
    Label note = null;
    if (onlyInside) {
      var icon = new FontIcon(FontAwesomeSolid.INFO_CIRCLE);
      icon.setIconSize(11);
      icon.setIconColor(Color.web("#cfe0ff"));
      note = new Label(tr("dragGhost.onlyInside"), icon);
      note.setGraphicTextGap(6);
      note.setStyle("-fx-background-color: rgba(52, 78, 120, 0.94); -fx-text-fill: #ffffff;"
          + "-fx-background-radius: 6; -fx-font-size: 11px;");
      note.setPadding(new Insets(3, 8, 3, 8));
      note.setMinWidth(0);
    }
    var content = content(label, note);
    // As the root of a scene it would get the background of the windows.
    content.setStyle("-fx-background-color: transparent;");
    var scene = new Scene(content);
    scene.setFill(Color.TRANSPARENT);
    content.applyCss();
    content.layout();
    var parameters = new SnapshotParameters();
    parameters.setFill(Color.TRANSPARENT);
    return content.snapshot(parameters, null);
  }

  /**
   * The name of the only file, or how many there are.
   */
  static String filesTitle(java.util.List<String> names) {
    return names.size() == 1 ? names.getFirst() : tr("dragGhost.files", names.size());
  }

  private static Pane content(Label title, Label note) {
    var box = box();
    var titleBox = titleBox(title, note);
    titleBox.relocate(LEFT + GAP, 0);
    var content = new Pane(box, titleBox);
    content.setPrefSize(LEFT + GAP + TITLE_WIDTH, HEIGHT);
    return content;
  }

  private static Region box() {
    var box = new Region();
    box.setStyle("-fx-background-color: rgba(220, 232, 255, 0.28);"
        + "-fx-border-color: rgba(255, 255, 255, 0.65); -fx-border-width: 1;"
        + "-fx-background-radius: 10; -fx-border-radius: 10;");
    box.setPrefSize(WIDTH, HEIGHT);
    box.resizeRelocate(0, 0, WIDTH, HEIGHT);
    return box;
  }

  private static VBox titleBox(Label title, Label note) {
    title.setStyle("-fx-background-color: rgba(38, 38, 42, 0.92); -fx-text-fill: #f2f2f2;"
        + "-fx-background-radius: 6; -fx-font-size: 12px;");
    title.setPadding(new Insets(4, 9, 4, 9));
    title.setMinWidth(0);
    // As wide as the text, and cut where it would be too long.
    var titleBox = new VBox(4, title);
    if (note != null) {
      titleBox.getChildren().add(note);
    }
    titleBox.setAlignment(Pos.CENTER_LEFT);
    titleBox.setFillWidth(false);
    titleBox.setPrefSize(TITLE_WIDTH, HEIGHT);
    titleBox.resize(TITLE_WIDTH, HEIGHT);
    return titleBox;
  }

  /**
   * Shows the ghost at this point of the screen, or moves it there.
   */
  void show(Node owner, String text, double screenX, double screenY) {
    title.setText(text);
    title.setVisible(!text.isBlank());
    double y = screenY - HEIGHT / 2;
    place(boxPopup, owner, screenX - LEFT, y);
    place(titlePopup, owner, screenX + GAP, y);
  }

  private static void place(Popup popup, Node owner, double x, double y) {
    if (popup.isShowing()) {
      popup.setX(x);
      popup.setY(y);
    } else if (owner.getScene() != null && owner.getScene().getWindow() != null) {
      popup.show(owner.getScene().getWindow(), x, y);
    }
  }

  void hide() {
    boxPopup.hide();
    titlePopup.hide();
  }
}
