package app.tessilla.ui;

import app.tessilla.files.PathCompletion;
import javafx.animation.PauseTransition;
import javafx.event.ActionEvent;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Popup;
import javafx.util.Duration;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.util.List;
import java.util.function.Consumer;

/**
 * Suggests the folders under a path while it is typed. {@code Tab} completes the name and goes on
 * with its contents; {@code Enter} on a suggestion, or a click, opens it. Without a choice
 * {@code Enter} opens what was typed.
 */
final class PathSuggestions {

  /**
   * Finds the names of the folders inside another one.
   */
  interface Source {

    /**
     * Must not wait: the answer comes later, on the JavaFX thread, and is empty after a problem.
     *
     * @param parent folder as it was typed, which ends with a separator, or an empty string
     */
    void find(String parent, Consumer<List<String>> onFound);
  }

  /**
   * Whoever types a whole path quickly does not need the folders in between, and the server is spared.
   */
  private static final Duration DELAY = Duration.millis(150);
  private static final double ROW_HEIGHT = 26;
  private static final int MAX_ROWS = 10;
  private static final double MAX_WIDTH = 480;

  private final TextField field;
  private final String separators;
  private final Source source;
  private final Popup popup = new Popup();
  private final ListView<String> list = new ListView<>();
  private final PauseTransition delay = new PauseTransition(DELAY);
  /**
   * The folder whose names were asked for, or null.
   */
  private String asked;
  /**
   * The names in {@link #asked}, or null until the answer comes.
   */
  private List<String> names;
  private boolean quiet;

  /**
   * @param separators characters that separate the folders; the first one is added after a name
   */
  PathSuggestions(TextField field, String separators, Source source) {
    this.field = field;
    this.separators = separators;
    this.source = source;
    list.setFixedCellSize(ROW_HEIGHT);
    // The keyboard stays in the field.
    list.setFocusTraversable(false);
    list.getStyleClass().add("path-suggestions");
    list.setCellFactory(_ -> new Suggestion());
    popup.getContent().add(list);
    popup.setAutoHide(true);
    popup.setConsumeAutoHidingEvents(false);
    // Esc is handled here, so that it does nothing else.
    popup.setHideOnEscape(false);
    delay.setOnFinished(_ -> ask());
    field.textProperty().subscribe((_, _) -> typed());
    field.addEventFilter(KeyEvent.KEY_PRESSED, this::onKey);
    field.addEventHandler(ActionEvent.ACTION, _ -> forget());
    field.focusedProperty().subscribe((_, focused) -> {
      if (!focused) {
        forget();
      }
    });
    field.sceneProperty().subscribe((_, _) -> forget());
  }

  /**
   * Shows the folder that is open, which needs no suggestions.
   */
  void setPath(String path) {
    forget();
    setQuietly(path);
  }

  boolean isShowing() {
    return popup.isShowing();
  }

  /**
   * The names that are suggested now.
   */
  List<String> shown() {
    return isShowing() ? List.copyOf(list.getItems()) : List.of();
  }

  private void setQuietly(String text) {
    quiet = true;
    try {
      field.setText(text);
    } finally {
      quiet = false;
    }
  }

  private void typed() {
    if (quiet || field.getScene() == null || field.getScene().getFocusOwner() != field) {
      return;
    }
    if (completion().parent().equals(asked)) {
      delay.stop();
      update();
    } else {
      popup.hide();
      delay.playFromStart();
    }
  }

  private PathCompletion completion() {
    return PathCompletion.of(field.getText(), separators);
  }

  private void ask() {
    var parent = completion().parent();
    asked = parent;
    names = null;
    source.find(parent, found -> {
      // In the meantime the user may have typed another folder, or opened one.
      if (parent.equals(asked)) {
        names = found;
        update();
      }
    });
  }

  private void update() {
    var completion = completion();
    if (names == null || !completion.parent().equals(asked)) {
      return;
    }
    var matches = completion.matches(names);
    if (matches.isEmpty() || field.getScene() == null || field.getScene().getWindow() == null) {
      popup.hide();
      return;
    }
    list.getItems().setAll(matches);
    // Nothing is chosen by itself: Enter must open what is written.
    list.getSelectionModel().clearSelection();
    list.scrollTo(0);
    double width = Math.min(field.getWidth(), MAX_WIDTH);
    double height = Math.min(matches.size(), MAX_ROWS) * ROW_HEIGHT + 2;
    list.setMinSize(width, height);
    list.setPrefSize(width, height);
    list.setMaxSize(width, height);
    if (!popup.isShowing()) {
      // It gets the style sheets of the window, but not its theme.
      popup.getScene().getPreferences().setColorScheme(field.getScene().getPreferences().getColorScheme());
      var corner = field.localToScreen(0, field.getHeight());
      popup.show(field, corner.getX(), corner.getY());
    }
  }

  private void forget() {
    delay.stop();
    asked = null;
    names = null;
    popup.hide();
  }

  private void onKey(KeyEvent event) {
    if (event.isControlDown() || event.isAltDown() || event.isShiftDown() || event.isMetaDown()) {
      return;
    }
    boolean showing = popup.isShowing();
    switch (event.getCode()) {
      case DOWN -> {
        event.consume();
        if (showing) {
          move(1);
        } else {
          ask();
        }
      }
      case UP -> {
        if (showing) {
          event.consume();
          move(-1);
        }
      }
      case TAB -> {
        if (showing) {
          event.consume();
          var chosen = list.getSelectionModel().getSelectedItem();
          complete(chosen == null ? list.getItems().getFirst() : chosen);
        }
      }
      case ENTER -> {
        var chosen = list.getSelectionModel().getSelectedItem();
        if (showing && chosen != null) {
          event.consume();
          open(chosen);
        }
      }
      case ESCAPE -> {
        if (showing) {
          event.consume();
          forget();
        }
      }
      default -> {
      }
    }
  }

  private void move(int step) {
    int size = list.getItems().size();
    int current = list.getSelectionModel().getSelectedIndex();
    int next = current < 0 ? (step > 0 ? 0 : size - 1) : Math.floorMod(current + step, size);
    list.getSelectionModel().clearAndSelect(next);
    list.scrollTo(Math.max(0, next - MAX_ROWS + 1));
  }

  /**
   * Writes the name, and goes on with the folders inside it.
   */
  private void complete(String name) {
    field.setText(completion().parent() + name + separators.charAt(0));
    field.end();
  }

  private void open(String name) {
    setQuietly(completion().parent() + name);
    field.end();
    field.fireEvent(new ActionEvent(field, field));
  }

  private final class Suggestion extends ListCell<String> {

    private Suggestion() {
      // Before the list takes the keyboard for itself.
      addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
        event.consume();
        if (event.getButton() == MouseButton.PRIMARY && getItem() != null) {
          open(getItem());
        }
      });
    }

    @Override
    protected void updateItem(String name, boolean empty) {
      super.updateItem(name, empty);
      setText(empty ? null : name);
      setGraphic(empty ? null : Icons.icon(FontAwesomeSolid.FOLDER));
    }
  }
}
