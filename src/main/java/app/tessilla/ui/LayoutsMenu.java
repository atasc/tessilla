package app.tessilla.ui;

import app.tessilla.workspace.LayoutLibrary;
import app.tessilla.workspace.LayoutLibrary.Layout;
import app.tessilla.workspace.SavedWorkspace;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static app.tessilla.i18n.Texts.tr;

/**
 * The saved arrangements of tabs beside the tabs: one click opens one again, with its connections,
 * and the tab that is shown, or the whole window, can be added to them. They are read again every time.
 */
public final class LayoutsMenu {

  /**
   * Asks the name of an arrangement, and what it keeps.
   */
  @FunctionalInterface
  public interface Names {

    /**
     * @param tabs the tabs of the window: with only one there is nothing to choose
     * @return the answer, or empty if the user gave up
     */
    Optional<Choice> ask(String suggested, int tabs);
  }

  /**
   * @param wholeWindow all the tabs of the window, and not only the one that is shown
   */
  public record Choice(String name, boolean wholeWindow) {
  }

  private final LayoutLibrary library;
  private final Supplier<SavedWorkspace> current;
  private final Consumer<SavedWorkspace> onOpen;
  private final Names names;
  private final Predicate<String> confirmReplace;
  private final Runnable onManage;
  private final Consumer<String> onProblem;

  /**
   * @param current        the arrangement of the window, with the keys of its sessions
   * @param onOpen         opens an arrangement in the window
   * @param confirmReplace asks whether to replace the arrangement with the given name
   * @param onManage       shows the window that renames, sorts and deletes them
   * @param onProblem      tells that the arrangements could not be read or saved, with the reason
   */
  public LayoutsMenu(LayoutLibrary library, Supplier<SavedWorkspace> current, Consumer<SavedWorkspace> onOpen,
                     Names names, Predicate<String> confirmReplace, Runnable onManage,
                     Consumer<String> onProblem) {
    this.library = library;
    this.current = current;
    this.onOpen = onOpen;
    this.names = names;
    this.confirmReplace = confirmReplace;
    this.onManage = onManage;
    this.onProblem = onProblem;
  }

  public List<MenuItem> items() {
    var items = new ArrayList<MenuItem>();
    try {
      var layouts = library.load();
      for (var layout : layouts) {
        var item = item(layout.name(), FontAwesomeSolid.TH_LARGE, () -> onOpen.accept(layout.workspace()));
        item.setId("layout-" + layouts.indexOf(layout));
        items.add(item);
      }
      if (layouts.isEmpty()) {
        var none = new MenuItem(tr("layoutsMenu.none"));
        none.setDisable(true);
        items.add(none);
      }
    } catch (IOException e) {
      items.add(item(tr("layoutsMenu.unavailable"), FontAwesomeSolid.EXCLAMATION_TRIANGLE,
          () -> onProblem.accept(e.getMessage())));
    }
    items.add(new SeparatorMenuItem());
    var save = item(tr("layoutsMenu.save"), FontAwesomeSolid.SAVE, this::saveCurrent);
    save.setId("save-layout");
    items.add(save);
    var manage = item(tr("layoutsMenu.manage"), FontAwesomeSolid.LIST, onManage);
    manage.setId("manage-layouts");
    items.add(manage);
    return items;
  }

  /**
   * Asks a name and adds the arrangement of the tab that is shown, or of the whole window, to the saved ones. A name already used
   * replaces that arrangement, if the user agrees.
   */
  public void saveCurrent() {
    try {
      var layouts = library.load();
      var workspace = current.get();
      if (workspace.tabs().isEmpty()) {
        return;
      }
      var choice = names.ask(tr("layoutsMenu.suggested", layouts.size() + 1), workspace.tabs().size());
      if (choice.isEmpty()) {
        return;
      }
      var layout = new Layout(choice.get().name(),
          choice.get().wholeWindow() ? workspace : workspace.selectedOnly());
      int existing = LayoutLibrary.indexOf(layouts, layout.name());
      if (existing >= 0 && !confirmReplace.test(layouts.get(existing).name())) {
        return;
      }
      library.save(LayoutLibrary.with(layouts, layout));
    } catch (IOException | IllegalArgumentException e) {
      onProblem.accept(e.getMessage());
    }
  }

  /**
   * Asks the name of an arrangement in a small window.
   *
   * @param style gives the window the theme of the others
   */
  public static Optional<Choice> askName(Window owner, Consumer<Scene> style, String title, String suggested,
                                         int tabs) {
    var field = new TextField(suggested);
    field.setId("layout-name");
    field.setPrefColumnCount(30);
    var explanation = new Label(tr("layoutsMenu.nameHelp"));
    explanation.setWrapText(true);
    explanation.setMaxWidth(380);
    var save = new ButtonType(tr("common.save"), ButtonBar.ButtonData.OK_DONE);
    // The tab alone by default: the others of the window would open again with it.
    var group = new ToggleGroup();
    var tab = new RadioButton(tr("layoutsMenu.thisTab"));
    tab.setId("layout-tab");
    tab.setToggleGroup(group);
    tab.setSelected(true);
    var window = new RadioButton(tr("layoutsMenu.wholeWindow", tabs));
    window.setId("layout-window");
    window.setToggleGroup(group);
    var content = new VBox(10, explanation, field);
    if (tabs > 1) {
      content.getChildren().add(new VBox(6, tab, window));
    }
    var dialog = new Dialog<Choice>();
    dialog.initOwner(owner);
    var pane = dialog.getDialogPane();
    style.accept(pane.getScene());
    dialog.setTitle("Tessilla");
    dialog.setHeaderText(title);
    pane.setContent(content);
    pane.getButtonTypes().setAll(save, new ButtonType(tr("common.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE));
    ((Button) pane.lookupButton(save)).disableProperty().bind(field.textProperty().map(String::isBlank));
    dialog.setResultConverter(type -> type == save && !field.getText().isBlank()
        ? new Choice(field.getText().strip(), window.isSelected()) : null);
    dialog.setOnShown(_ -> {
      field.requestFocus();
      field.selectAll();
    });
    return dialog.showAndWait();
  }

  private static MenuItem item(String text, Ikon ikon, Runnable action) {
    var item = new MenuItem(text, Icons.icon(ikon));
    item.setMnemonicParsing(false);
    item.setOnAction(_ -> action.run());
    return item;
  }
}
