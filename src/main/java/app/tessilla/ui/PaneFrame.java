package app.tessilla.ui;

import app.tessilla.layout.PaneId;
import app.tessilla.terminal.TerminalSession;
import javafx.beans.binding.BooleanExpression;
import javafx.beans.value.ObservableValue;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.shape.Rectangle;
import javafx.util.Subscription;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import static app.tessilla.i18n.Texts.tr;

/**
 * A terminal with the header used to identify, drag and manage it.
 */
final class PaneFrame extends BorderPane {

  private static final PseudoClass ACTIVE = PseudoClass.getPseudoClass("active");
  /**
   * Of the corners of the card, as in workspace.css.
   */
  private static final double RADIUS = 8;

  private final PaneId paneId;
  private final TerminalSession.Factory factory;
  private final TerminalPane terminal;
  private final HBox header;
  private final Button menuButton = new Button("⋮");
  private final Label title = new Label();
  private final Subscription titleChanges;

  /**
   * What the buttons of the header do, besides the menu.
   */
  record Actions(Runnable files, Runnable forwards, Runnable fileManager) {
  }

  /**
   * @param onTitleChange called when the title changes, until {@link #release}
   * @param actions       what the buttons of the header do, or null for a frame without them
   */
  PaneFrame(PaneId paneId, TerminalSession.Factory factory, TerminalPane terminal, Runnable onTitleChange,
            Actions actions) {
    this.paneId = paneId;
    this.factory = factory;
    this.terminal = terminal;

    titleChanges = terminal.titleProperty().subscribe((_, _) -> onTitleChange.run());
    title.textProperty().bind(terminal.titleProperty()
        .map(text -> text.isEmpty() ? tr("paneFrame.terminal") : text));
    title.setMaxWidth(Double.MAX_VALUE);
    title.setMinWidth(0);
    HBox.setHgrow(title, Priority.ALWAYS);
    menuButton.setFocusTraversable(false);
    menuButton.setAccessibleText(tr("paneFrame.menu"));
    header = new HBox(title);
    if (actions != null) {
      // The three of the menu that are used while working, within reach of one click. They are
      // off until the session can do them, which is why the terminal says so with a property.
      header.getChildren().addAll(
          tool(FontAwesomeSolid.FOLDER_OPEN, "pane-files", tr("workspaceView.files"),
              actions.files(), terminal.hasFilesProperty()),
          tool(FontAwesomeSolid.COLUMNS, "pane-file-manager", tr("workspaceView.fileManager"),
              actions.fileManager(), terminal.hasFilesProperty()),
          tool(FontAwesomeSolid.NETWORK_WIRED, "pane-forwards", tr("workspaceView.forwards"),
              actions.forwards(), terminal.hasForwardsProperty()));
    }
    header.getChildren().add(menuButton);
    header.setAlignment(Pos.CENTER_LEFT);
    header.getStyleClass().add("pane-header");

    getStyleClass().add("pane-frame");
    setMinSize(0, 0);
    terminal.setMinSize(0, 0);
    setTop(header);
    setCenter(terminal);
    // A card with round corners: the terminal must not show past them.
    var clip = new Rectangle();
    clip.setArcWidth(2 * RADIUS);
    clip.setArcHeight(2 * RADIUS);
    clip.widthProperty().bind(widthProperty());
    clip.heightProperty().bind(heightProperty());
    setClip(clip);
  }

  /**
   * A button of the header, hidden away in its slot so that it keeps its tooltip while it is off.
   */
  private static Node tool(Ikon icon, String id, String text, Runnable action,
                           ObservableValue<Boolean> enabled) {
    var button = Icons.button(icon, id, text, action);
    button.getStyleClass().add("pane-tool");
    button.disableProperty().bind(BooleanExpression.booleanExpression(enabled).not());
    return new IconSlot(button);
  }

  PaneId paneId() {
    return paneId;
  }

  TerminalSession.Factory factory() {
    return factory;
  }

  TerminalPane terminal() {
    return terminal;
  }

  Node header() {
    return header;
  }

  Button menuButton() {
    return menuButton;
  }

  /**
   * Lets go of the terminal, so it can be shown elsewhere. The frame cannot be used any more.
   */
  void release() {
    titleChanges.unsubscribe();
    title.textProperty().unbind();
    setCenter(null);
  }

  String title() {
    var title = terminal.titleProperty().get();
    return title.isEmpty() ? tr("paneFrame.terminal") : title;
  }

  void setActive(boolean active) {
    pseudoClassStateChanged(ACTIVE, active);
  }
}
