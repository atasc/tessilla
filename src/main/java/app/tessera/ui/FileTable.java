package app.tessera.ui;

import app.tessera.files.FileEntry;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.input.MouseButton;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

/** A list of files, local or remote. Folders always come first. */
final class FileTable<T extends FileEntry> extends TableView<T> {

    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.systemDefault());
    private static final String PERMISSIONS = "rwxrwxrwx";

    private final TableColumn<T, T> permissions;
    private final TableColumn<T, T> owner;

    /** @param onActivate called with a double click */
    FileTable(Consumer<T> onActivate) {
        var byName = Comparator.comparing((T file) -> file.name(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(FileEntry::name);
        var foldersFirst = Comparator.comparing((T file) -> !file.folder());
        getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        setColumnResizePolicy(CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        addColumn("Nome", 260, byName, file ->
                file.label() + (file.folder() ? "/" : "") + (file.link() ? "  (link)" : "")).setMinWidth(80);
        addColumn("Dimensione", 100, Comparator.comparingLong(FileEntry::size), file ->
                file.regular() ? TransferRow.size(file.size()) : "");
        addColumn("Modificato", 130, Comparator.comparing(FileEntry::modified), file -> DATE.format(file.modified()));
        permissions = addColumn("Permessi", 85, Comparator.comparingInt(FileEntry::permissions),
                file -> permissions(file.permissions()));
        owner = addColumn("Proprietario", 105, Comparator.comparing(FileEntry::owner),
                file -> app.tessera.files.RemoteFile.visible(file.owner()));
        setDetailed(false);
        setSortPolicy(table -> {
            // Null when no column is chosen.
            var chosen = table.getComparator();
            FXCollections.sort(table.getItems(), chosen == null
                    ? foldersFirst.thenComparing(byName)
                    : foldersFirst.thenComparing(chosen).thenComparing(byName));
            return true;
        });
        setRowFactory(_ -> {
            var row = new TableRow<T>();
            row.setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2 && !row.isEmpty()) {
                    onActivate.accept(row.getItem());
                }
            });
            return row;
        });
    }

    /** Shows or hides the columns that need more space. */
    void setDetailed(boolean detailed) {
        permissions.setVisible(detailed);
        owner.setVisible(detailed);
    }

    /** Shows other files, in the current order. Files that are still there stay selected. */
    void show(List<T> files) {
        var selected = selected();
        getItems().setAll(files);
        sort();
        getSelectionModel().clearSelection();
        selected.stream().filter(getItems()::contains).forEach(getSelectionModel()::select);
    }

    List<T> selected() {
        return List.copyOf(getSelectionModel().getSelectedItems());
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

    private TableColumn<T, T> addColumn(String title, double width, Comparator<? super T> order,
                                        Function<T, String> text) {
        var column = new TableColumn<T, T>(title);
        column.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue()));
        column.setCellFactory(_ -> new TableCell<>() {
            @Override
            protected void updateItem(T file, boolean empty) {
                super.updateItem(file, empty);
                setText(empty || file == null ? null : text.apply(file));
            }
        });
        column.setComparator(order::compare);
        column.setReorderable(false);
        column.setPrefWidth(width);
        // Keeps the titles whole. The name has more space, so it can give some up.
        column.setMinWidth(width);
        getColumns().add(column);
        return column;
    }
}
