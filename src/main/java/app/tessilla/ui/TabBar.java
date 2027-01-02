package app.tessilla.ui;

import app.tessilla.workspace.TabId;
import app.tessilla.workspace.TabState;
import io.github.vlaaad.ghosttyfx.Progress;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.HeaderBar;
import javafx.scene.layout.HeaderDragType;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

import static app.tessilla.i18n.Texts.tr;

/**
 * Shows one header per tab. Headers are reused, so a gesture that starts on one is not interrupted.
 */
final class TabBar extends HBox {

  private static final PseudoClass SELECTED = PseudoClass.getPseudoClass("selected");
  private static final PseudoClass FAILED = PseudoClass.getPseudoClass("failed");
  private static final PseudoClass PAUSED = PseudoClass.getPseudoClass("paused");
  private static final PseudoClass DROP_INTO = PseudoClass.getPseudoClass("drop-into");

  private final Map<TabId, Header> headers = new HashMap<>();
  private final HBox list = new HBox();
  /**
   * Where a dragged tab would go: a bar in the gap between two tabs.
   */
  private final Region gapMarker = new Region();
  /**
   * Keeps the other buttons on the right, where they do not move when tabs change.
   */
  private final Region space = new Region();
  /**
   * What the bar says, at the left of the buttons on the right, or null.
   */
  private Node notice;
  private final Button add = new Button("+");
  private final Consumer<Header> onHeaderCreated;
  private final BiConsumer<TabId, String> onRename;
  private final Runnable onEditEnd;

  private List<TabId> order = List.of();
  /**
   * The headers of the pages, after those of the terminals.
   */
  private List<Node> pages = List.of();
  private Header editing;

  TabBar(Runnable onNewTab, Consumer<Header> onHeaderCreated, BiConsumer<TabId, String> onRename,
         Runnable onEditEnd) {
    this.onHeaderCreated = onHeaderCreated;
    this.onRename = onRename;
    this.onEditEnd = onEditEnd;
    add.setFocusTraversable(false);
    add.setAccessibleText(tr("tabBar.newTab"));
    add.setMinWidth(USE_PREF_SIZE);
    add.setOnAction(_ -> onNewTab.run());
    list.setMinWidth(0);
    list.getStyleClass().add("tab-list");
    HBox.setHgrow(space, Priority.ALWAYS);
    gapMarker.getStyleClass().add("tab-gap-marker");
    gapMarker.setManaged(false);
    gapMarker.setMouseTransparent(true);
    gapMarker.setVisible(false);
    getChildren().addAll(list, add, space, gapMarker);
    getStyleClass().add("tab-bar");
    setAlignment(Pos.CENTER_LEFT);
    setMinWidth(0);
  }

  /**
   * @param alert    what the programs of a tab said to call the user, or an empty string
   * @param progress how far the program of a tab is, or null
   */
  void update(List<TabState> tabs, Optional<TabId> shown, Function<TabState, String> title,
              Function<TabState, String> alert, Function<TabState, Progress> progress) {
    order = tabs.stream().map(TabState::id).toList();
    headers.keySet().retainAll(order);
    for (var tab : tabs) {
      var header = headers.computeIfAbsent(tab.id(), id -> {
        var created = new Header(id);
        onHeaderCreated.accept(created);
        return created;
      });
      header.title.setText(title.apply(tab));
      header.setAlert(alert.apply(tab));
      header.setProgress(progress.apply(tab));
      header.pseudoClassStateChanged(SELECTED, shown.equals(Optional.of(tab.id())));
    }
    showHeaders();
  }

  /**
   * Shows the headers of the pages, like the settings, after those of the terminals.
   */
  void setPages(List<Node> headers) {
    pages = List.copyOf(headers);
    showHeaders();
  }

  private void showHeaders() {
    var nodes = new ArrayList<Node>(order.stream().map(headers::get).toList());
    nodes.addAll(pages);
    if (!list.getChildren().equals(nodes)) {
      list.getChildren().setAll(nodes);
    }
  }

  /**
   * For a bar in place of the title bar: where there is no tab or button, the pointer moves the
   * window, as on a title bar. The tabs, the buttons and what the bar says keep their clicks.
   */
  void moveWindowFromEmptySpace() {
    for (var node : List.<Node>of(this, list, space)) {
      HeaderBar.setDragType(node, HeaderDragType.TRANSPARENT);
    }
  }

  /**
   * Adds a button next to the one that opens a new tab, where the tabs are.
   */
  void addBesideTabs(Button button) {
    button.setFocusTraversable(false);
    button.setMinWidth(USE_PREF_SIZE);
    getChildren().add(getChildren().indexOf(add) + 1, button);
  }

  /**
   * Adds a button on the right.
   */
  Button addButton(String text, Runnable action) {
    var button = new Button(text);
    button.setFocusTraversable(false);
    button.setMinWidth(USE_PREF_SIZE);
    button.setOnAction(_ -> action.run());
    getChildren().add(button);
    return button;
  }

  /**
   * Shows something to say at the left of the buttons on the right, in place of the one shown;
   * null removes it.
   */
  void setNotice(Node shown) {
    getChildren().remove(notice);
    notice = shown;
    if (shown != null) {
      getChildren().add(getChildren().indexOf(space) + 1, shown);
    }
  }

  boolean isEditing() {
    return editing != null;
  }

  void startRename(TabId id, String currentName) {
    headers.get(id).edit(currentName);
  }

  /**
   * What the mark on a tab says, or an empty string if there is none.
   */
  String alertOn(TabId id) {
    return headers.get(id).alert();
  }

  /**
   * The progress written on a tab, or an empty string if there is none.
   */
  String progressOn(TabId id) {
    return headers.get(id).progress.getText();
  }

  Optional<TabId> tabAt(double sceneX, double sceneY) {
    return order.stream()
        .filter(id -> {
          var header = headers.get(id);
          return header.contains(header.sceneToLocal(sceneX, sceneY));
        })
        .findFirst();
  }

  /**
   * Whether the pointer is on the central half of the given header.
   */
  boolean isOverCenter(TabId id, double sceneX) {
    var header = headers.get(id);
    double x = header.sceneToLocal(sceneX, 0).getX();
    return x > header.getWidth() / 4 && x < header.getWidth() * 3 / 4;
  }

  /**
   * Index of the gap between tabs closest to the pointer.
   */
  int gapAt(double sceneX) {
    int gap = 0;
    for (var id : order) {
      var header = headers.get(id);
      if (header.sceneToLocal(sceneX, 0).getX() > header.getWidth() / 2) {
        gap++;
      }
    }
    return gap;
  }

  void showGap(int gap) {
    clearDropHints();
    if (order.isEmpty()) {
      return;
    }
    boolean before = gap < order.size();
    var header = headers.get(before ? order.get(gap) : order.getLast());
    var bounds = sceneToLocal(header.localToScene(header.getLayoutBounds()));
    // In the middle of the space between the tabs, or just out of the last one.
    double half = list.getSpacing() / 2;
    double center = before ? bounds.getMinX() - half : bounds.getMaxX() + half;
    double width = gapMarker.prefWidth(-1);
    double overhang = 3;
    gapMarker.resizeRelocate(Math.max(0, center - width / 2), bounds.getMinY() - overhang,
        width, bounds.getHeight() + 2 * overhang);
    gapMarker.setVisible(true);
    gapMarker.toFront();
  }

  /**
   * Whether the bar that shows where a dragged tab would go is shown.
   */
  boolean isGapShown() {
    return gapMarker.isVisible();
  }

  void showDropInto(TabId id) {
    clearDropHints();
    headers.get(id).pseudoClassStateChanged(DROP_INTO, true);
  }

  void clearDropHints() {
    gapMarker.setVisible(false);
    headers.values().forEach(header -> header.pseudoClassStateChanged(DROP_INTO, false));
  }

  final class Header extends HBox {

    private final TabId tabId;
    private final Label title = new Label();
    private final Label progress = new Label();
    private final Button close = new Button("×");
    /**
     * Shown over the whole header while a program calls the user.
     */
    private Tooltip alert;

    private Header(TabId tabId) {
      this.tabId = tabId;
      title.setMaxWidth(Double.MAX_VALUE);
      title.setMinWidth(0);
      HBox.setHgrow(title, Priority.ALWAYS);
      close.setFocusTraversable(false);
      close.setMinWidth(USE_PREF_SIZE);
      close.setAccessibleText(tr("tabBar.closeTab"));
      progress.getStyleClass().add("tab-progress");
      progress.setMinWidth(USE_PREF_SIZE);
      progress.setManaged(false);
      progress.setVisible(false);
      getChildren().addAll(title, progress, close);
      getStyleClass().add("tab-header");
      setAlignment(Pos.CENTER_LEFT);
    }

    TabId tabId() {
      return tabId;
    }

    Button closeButton() {
      return close;
    }

    private void setAlert(String text) {
      if (text.equals(alert == null ? "" : alert.getText())) {
        return;
      }
      if (alert != null) {
        Tooltip.uninstall(this, alert);
        alert = null;
        title.setGraphic(null);
      }
      if (!text.isEmpty()) {
        alert = new Tooltip(text);
        alert.setWrapText(true);
        alert.setMaxWidth(420);
        Tooltip.install(this, alert);
        title.setGraphic(Icons.icon(FontAwesomeSolid.BELL, "tab-alert"));
      }
      setAccessibleHelp(text.isEmpty() ? null : text);
    }

    private void setProgress(Progress value) {
      progress.setVisible(value != null);
      progress.setManaged(value != null);
      progress.setText(switch (value) {
        case null -> "";
        case Progress.Determinate(_, int percentage) -> percentage + "%";
        case Progress.Indeterminate(var state) -> state == Progress.State.FAILED ? "!" : "…";
      });
      progress.pseudoClassStateChanged(FAILED, value != null && value.state() == Progress.State.FAILED);
      progress.pseudoClassStateChanged(PAUSED, value != null && value.state() == Progress.State.PAUSED);
    }

    /**
     * What the mark on the tab says, or an empty string if there is none.
     */
    String alert() {
      return alert == null ? "" : alert.getText();
    }

    private void edit(String currentName) {
      if (editing != null) {
        return;
      }
      editing = this;
      var field = new TextField(currentName);
      field.setPromptText(tr("tabBar.automatic"));
      field.setMinWidth(0);
      HBox.setHgrow(field, Priority.ALWAYS);
      getChildren().set(0, field);
      field.requestFocus();
      field.selectAll();
      field.setOnAction(_ -> finish(field, true));
      field.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
        if (event.getCode() == KeyCode.ESCAPE) {
          event.consume();
          finish(field, false);
        }
      });
      field.focusedProperty().subscribe((_, focused) -> {
        if (!focused) {
          finish(field, true);
        }
      });
    }

    private void finish(TextField field, boolean save) {
      if (editing != this) {
        return;
      }
      editing = null;
      getChildren().set(0, title);
      if (save) {
        onRename.accept(tabId, field.getText());
      }
      onEditEnd.run();
    }
  }
}
