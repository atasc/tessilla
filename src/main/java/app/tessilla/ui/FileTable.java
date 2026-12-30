package app.tessilla.ui;

import app.tessilla.files.FileEntry;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.IntegerBinding;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.scene.control.*;
import javafx.scene.input.MouseButton;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static app.tessilla.i18n.Texts.tr;

/**
 * A list of files, local or remote. Folders always come first, after the row that opens the folder
 * above. That row is not a file: no operation on the selected files can ever receive it.
 */
final class FileTable<T extends FileEntry> extends TableView<FileTable.Row<T>> {

  sealed interface Row<T> {
  }

  /**
   * Opens the folder above.
   */
  record Up<T>() implements Row<T> {
  }

  record Entry<T>(T file) implements Row<T> {
  }

  private static final DateTimeFormatter DATE =
      DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.systemDefault());
  private static final String PERMISSIONS = "rwxrwxrwx";

  private final TableColumn<Row<T>, Row<T>> permissions;
  private final TableColumn<Row<T>, Row<T>> owner;
  private final Consumer<T> onActivate;
  private final Runnable onUp;
  private boolean detailed;
  private boolean withPermissions = true;
  private final IntegerBinding selectedCount = Bindings.createIntegerBinding(() -> {
    var rows = getSelectionModel().getSelectedItems();
    // The parent, if selected, is always the first row.
    return !rows.isEmpty() && rows.getFirst() instanceof Up ? rows.size() - 1 : rows.size();
  }, getSelectionModel().getSelectedItems());

  /**
   * @param onActivate called with a double click on a file
   * @param onUp       called with a double click on the row of the folder above
   */
  FileTable(Consumer<T> onActivate, Runnable onUp) {
    this.onActivate = onActivate;
    this.onUp = onUp;
    var byName = Comparator.comparing((T file) -> file.name(), String.CASE_INSENSITIVE_ORDER)
        .thenComparing(FileEntry::name);
    var foldersFirst = Comparator.comparing((T file) -> !file.folder());
    getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
    setColumnResizePolicy(CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
    addColumn(tr("common.name"), 260, byName, file ->
        file.label() + (file.folder() ? "/" : "") + (file.link() ? "  (link)" : "")).setMinWidth(80);
    addColumn(tr("fileTable.size"), 100, Comparator.comparingLong(FileEntry::size), file ->
        file.regular() ? TransferRow.size(file.size()) : "");
    addColumn(tr("fileTable.modified"), 130, Comparator.comparing(FileEntry::modified),
        // Some files have no time, like the folders of an object storage.
        file -> file.modified().equals(java.time.Instant.EPOCH) ? "" : DATE.format(file.modified()));
    permissions = addColumn(tr("fileTable.permissions"), 105, Comparator.comparingInt(FileEntry::permissions),
        file -> permissions(file.permissions()));
    owner = addColumn(tr("fileTable.owner"), 105, Comparator.comparing(FileEntry::owner),
        file -> app.tessilla.files.RemoteFile.visible(file.owner()));
    setDetailed(false);
    setSortPolicy(table -> {
      // Null when no column is chosen.
      var chosen = table.getComparator();
      var upFirst = Comparator.comparing((Row<T> row) -> !(row instanceof Up));
      FXCollections.sort(table.getItems(), chosen == null
          ? upFirst.thenComparing(byFile(foldersFirst.thenComparing(byName)))
          : upFirst.thenComparing(byFile(foldersFirst)).thenComparing(chosen)
          .thenComparing(byFile(byName)));
      return true;
    });
    setRowFactory(_ -> {
      var row = new TableRow<Row<T>>();
      row.setOnMouseClicked(event -> {
        if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2 && !row.isEmpty()) {
          open(row.getItem());
        }
      });
      return row;
    });
  }

  /**
   * Shows or hides the columns that need more space.
   */
  void setDetailed(boolean detailed) {
    this.detailed = detailed;
    permissions.setVisible(detailed && withPermissions);
    owner.setVisible(detailed && withPermissions);
  }

  /**
   * Hides the permissions and the owners of files that have none.
   */
  void setPermissionsShown(boolean shown) {
    withPermissions = shown;
    setDetailed(detailed);
  }

  /**
   * Shows other files, in the current order. Files that are still there stay selected.
   *
   * @param up whether there is a folder above
   */
  void show(List<T> files, boolean up) {
    // By name: a file that was just saved has another size and time, but it is the same file.
    var names = selected().stream().map(FileEntry::name).collect(Collectors.toSet());
    var rows = new ArrayList<Row<T>>(files.size() + (up ? 1 : 0));
    if (up) {
      rows.add(new Up<>());
    }
    files.forEach(file -> rows.add(new Entry<>(file)));
    getSelectionModel().clearSelection();
    getItems().setAll(rows);
    sort();
    getSelectionModel().clearSelection();
    if (names.isEmpty()) {
      return;
    }
    // Selecting each row by value searches the whole table again for every selected file.
    var indices = IntStream.range(0, getItems().size())
        .filter(i -> getItems().get(i) instanceof Entry<T>(var file) && names.contains(file.name()))
        .toArray();
    if (indices.length > 0) {
      getSelectionModel().selectIndices(indices[0], Arrays.copyOfRange(indices, 1, indices.length));
    }
  }

  /**
   * Selects only the file with a name, and scrolls to it. Does nothing if it is not shown.
   */
  void reveal(String name) {
    for (var row : getItems()) {
      if (row instanceof Entry<T>(var file) && file.name().equals(name)) {
        getSelectionModel().clearSelection();
        getSelectionModel().select(row);
        scrollTo(row);
        return;
      }
    }
  }

  /**
   * The files shown, in their order.
   */
  List<T> files() {
    return filesIn(getItems());
  }

  /**
   * The selected files. Never includes the folder above, even if its row is selected.
   */
  List<T> selected() {
    return filesIn(getSelectionModel().getSelectedItems());
  }

  /**
   * Number of selected files.
   */
  IntegerBinding selectedCount() {
    return selectedCount;
  }

  /**
   * Opens the selected row, if there is only one.
   */
  void openSelected() {
    var rows = getSelectionModel().getSelectedItems();
    if (rows.size() == 1) {
      open(rows.getFirst());
    }
  }

  private void open(Row<T> row) {
    switch (row) {
      case Up<T> _ -> onUp.run();
      case Entry<T>(var file) -> onActivate.accept(file);
      // The selection can be out of date while the rows change.
      case null -> {
      }
    }
  }

  private static <T> List<T> filesIn(List<Row<T>> rows) {
    var files = new ArrayList<T>();
    for (var row : rows) {
      if (row instanceof Entry<T>(var file)) {
        files.add(file);
      }
    }
    return List.copyOf(files);
  }

  private static <T> Comparator<Row<T>> byFile(Comparator<? super T> order) {
    return (a, b) -> a instanceof Entry<T>(var first) && b instanceof Entry<T>(var second)
        ? order.compare(first, second) : 0;
  }

  /**
   * Also shows the kind of file, beside its name.
   */
  private static final class Cell<T extends FileEntry> extends TableCell<Row<T>, Row<T>> {

    private final Function<T, String> text;
    private final boolean isName;

    private Cell(Function<T, String> text, boolean isName) {
      this.text = text;
      this.isName = isName;
    }

    @Override
    protected void updateItem(Row<T> row, boolean empty) {
      super.updateItem(row, empty);
      setText(switch (empty ? null : row) {
        case Up<T> _ -> isName ? ".." : "";
        case Entry<T>(var file) -> text.apply(file);
        case null -> null;
      });
      setGraphic(!isName ? null : switch (empty ? null : row) {
        case Up<T> _ -> Icons.icon(FontAwesomeSolid.LEVEL_UP_ALT, "folder-icon");
        case Entry<T>(var file) when file.folder() -> Icons.icon(FontAwesomeSolid.FOLDER, "folder-icon");
        case Entry<T>(var file) when file.link() -> Icons.icon(FontAwesomeSolid.LINK, "file-icon");
        case Entry<T> _ -> Icons.icon(FontAwesomeSolid.FILE, "file-icon");
        case null -> null;
      });
    }
  }

  Optional<T> selectedOne() {
    var selected = selected();
    return selected.size() == 1 ? Optional.of(selected.getFirst()) : Optional.empty();
  }

  static String permissions(int bits) {
    var text = new StringBuilder();
    for (int i = 0; i < PERMISSIONS.length(); i++) {
      text.append((bits & 0400 >> i) == 0 ? '-' : PERMISSIONS.charAt(i));
    }
    return text.toString();
  }

  private TableColumn<Row<T>, Row<T>> addColumn(String title, double width, Comparator<? super T> order,
                                                Function<T, String> text) {
    var column = new TableColumn<Row<T>, Row<T>>(title);
    column.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue()));
    boolean isName = getColumns().isEmpty();
    column.setCellFactory(_ -> new Cell<>(text, isName));
    column.setComparator(byFile(order));
    column.setReorderable(false);
    column.setPrefWidth(width);
    // Keeps the titles whole. The name has more space, so it can give some up.
    column.setMinWidth(width);
    getColumns().add(column);
    return column;
  }
}
