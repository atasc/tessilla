package app.tessilla.ui;

import app.tessilla.workspace.LayoutLibrary;
import app.tessilla.workspace.LayoutLibrary.Layout;
import app.tessilla.workspace.SavedWorkspace;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static app.tessilla.i18n.Texts.tr;

/**
 * The library of the saved arrangements of tabs: opens, renames, sorts and deletes them. Every
 * change is saved at once.
 */
public final class LayoutsPane extends BorderPane {

  private static final Logger LOG = LoggerFactory.getLogger(LayoutsPane.class);

  private final LayoutLibrary library;
  private final Consumer<SavedWorkspace> onOpen;
  private final Predicate<String> confirmDelete;
  private final ListView<Layout> list = new ListView<>();
  private final TextField name = new TextField();
  private final Button rename = button(tr("layoutsPane.rename"), "rename-layout", this::rename);
  private final Button up = iconButton(FontAwesomeSolid.ARROW_UP, tr("layoutsPane.up"), "layout-up", () -> move(-1));
  private final Button down = iconButton(FontAwesomeSolid.ARROW_DOWN, tr("layoutsPane.down"), "layout-down",
      () -> move(1));
  private final Button delete = iconButton(FontAwesomeSolid.TRASH, tr("common.delete"), "delete-layout",
      this::delete);
  private final Button open = button(tr("layoutsPane.open"), "open-layout", this::openSelected);
  private final Label error = new Label();

  /**
   * @param onOpen        opens an arrangement in the window used last
   * @param confirmDelete asks whether to delete the arrangement with the given name
   * @param onClose       closes the window
   */
  public LayoutsPane(LayoutLibrary library, Consumer<SavedWorkspace> onOpen, Predicate<String> confirmDelete,
                     Runnable onClose) {
    this.library = library;
    this.onOpen = onOpen;
    this.confirmDelete = confirmDelete;

    list.setId("layouts");
    list.setPlaceholder(new Label(tr("layoutsPane.none")));
    list.setCellFactory(_ -> new LayoutCell());
    list.getSelectionModel().selectedItemProperty().subscribe(this::showSelected);
    list.setOnMouseClicked(event -> {
      if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2) {
        openSelected();
      }
    });
    list.setOnKeyPressed(event -> {
      if (event.getCode() == KeyCode.ENTER) {
        openSelected();
      } else if (event.getCode() == KeyCode.DELETE) {
        delete();
      }
    });
    VBox.setVgrow(list, Priority.ALWAYS);

    name.setId("layout-new-name");
    name.setOnAction(_ -> rename());
    HBox.setHgrow(name, Priority.ALWAYS);
    var editing = new HBox(8, new Label(tr("common.name")), name, rename, up, down, delete);
    editing.setAlignment(Pos.CENTER_LEFT);

    var help = new Label(tr("layoutsPane.help"));
    help.setWrapText(true);
    help.setMinHeight(Region.USE_PREF_SIZE);
    var content = new VBox(12, help, list, editing);
    content.getStyleClass().add("settings-content");

    error.setId("layouts-error");
    error.setWrapText(true);
    Messages.message(error, Messages.Kind.ERROR);
    var space = new Region();
    HBox.setHgrow(space, Priority.ALWAYS);
    open.setDefaultButton(true);
    var buttons = new HBox(8, space, button(tr("common.close"), "close-layouts", onClose), open);
    buttons.getStyleClass().add("settings-buttons");

    getStyleClass().add("hosts-pane");
    getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
    setCenter(content);
    setBottom(new VBox(error, buttons));
    reload();
  }

  /**
   * Reads the arrangements again, keeping the selected one if it is still there.
   */
  public void reload() {
    var selected = list.getSelectionModel().getSelectedItem();
    try {
      list.getItems().setAll(library.load());
      error.setText("");
    } catch (IOException e) {
      LOG.warn("Could not read the saved arrangements", e);
      list.getItems().clear();
      error.setText(e.getMessage());
    }
    if (selected != null) {
      select(LayoutLibrary.indexOf(list.getItems(), selected.name()));
    } else if (!list.getItems().isEmpty()) {
      select(0);
    }
    showSelected(list.getSelectionModel().getSelectedItem());
  }

  private void select(int index) {
    if (index >= 0) {
      list.getSelectionModel().select(index);
      list.scrollTo(index);
    }
  }

  private void showSelected(Layout layout) {
    boolean none = layout == null;
    name.setText(none ? "" : layout.name());
    name.setDisable(none);
    rename.setDisable(none);
    delete.setDisable(none);
    open.setDisable(none);
    int index = list.getSelectionModel().getSelectedIndex();
    up.setDisable(none || index == 0);
    down.setDisable(none || index == list.getItems().size() - 1);
  }

  private void openSelected() {
    var layout = list.getSelectionModel().getSelectedItem();
    if (layout != null) {
      onOpen.accept(layout.workspace());
    }
  }

  private void rename() {
    int index = list.getSelectionModel().getSelectedIndex();
    if (index < 0) {
      return;
    }
    var layout = list.getItems().get(index);
    try {
      var renamed = new Layout(name.getText(), layout.workspace());
      int other = LayoutLibrary.indexOf(list.getItems(), renamed.name());
      if (other >= 0 && other != index) {
        throw new IllegalArgumentException(tr("layoutLibrary.sameName", renamed.name()));
      }
      var changed = new ArrayList<>(list.getItems());
      changed.set(index, renamed);
      store(changed, index);
    } catch (IllegalArgumentException e) {
      error.setText(e.getMessage());
    }
  }

  private void move(int offset) {
    int index = list.getSelectionModel().getSelectedIndex();
    int target = index + offset;
    if (index < 0 || target < 0 || target >= list.getItems().size()) {
      return;
    }
    var changed = new ArrayList<>(list.getItems());
    changed.add(target, changed.remove(index));
    store(changed, target);
  }

  private void delete() {
    int index = list.getSelectionModel().getSelectedIndex();
    if (index < 0 || !confirmDelete.test(list.getItems().get(index).name())) {
      return;
    }
    var changed = new ArrayList<>(list.getItems());
    changed.remove(index);
    store(changed, Math.min(index, changed.size() - 1));
  }

  private void store(List<Layout> changed, int selected) {
    try {
      library.save(changed);
      error.setText("");
      list.getItems().setAll(changed);
      list.getSelectionModel().clearSelection();
      select(selected);
      showSelected(list.getSelectionModel().getSelectedItem());
    } catch (IOException | IllegalArgumentException e) {
      LOG.warn("Could not save the arrangements", e);
      error.setText(tr("layoutsPane.notSaved", e.getMessage()));
    }
  }

  private static Button button(String text, String id, Runnable action) {
    var button = new Button(text);
    button.setId(id);
    button.setOnAction(_ -> action.run());
    return button;
  }

  private static Button iconButton(Ikon ikon, String text, String id, Runnable action) {
    var button = button("", id, action);
    button.setGraphic(Icons.icon(ikon));
    button.setTooltip(new Tooltip(text));
    button.setAccessibleText(text);
    return button;
  }

  /**
   * The name, and how many tabs and terminals open with it.
   */
  private static final class LayoutCell extends ListCell<Layout> {

    @Override
    protected void updateItem(Layout layout, boolean empty) {
      super.updateItem(layout, empty);
      if (empty || layout == null) {
        setText(null);
        setGraphic(null);
        return;
      }
      var title = new Label(layout.name());
      title.getStyleClass().add("layout-name");
      var details = new Label(tr("layoutsPane.details", layout.tabs(), layout.panes()));
      details.getStyleClass().add("layout-details");
      var box = new VBox(2, title, details);
      setText(null);
      setGraphic(box);
    }
  }
}
