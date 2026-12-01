package app.tessera.ui;

import app.tessera.files.FileEntry;
import app.tessera.files.FolderComparison;
import app.tessera.files.FolderComparison.Difference;
import app.tessera.files.FolderComparison.Kind;
import app.tessera.files.RemoteFile;
import app.tessera.files.Transfer.Direction;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.cell.CheckBoxTableCell;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Compares the two open folders, shows the differences and makes one folder like the other. Use on
 * the JavaFX thread only.
 */
final class SyncPane extends VBox {

    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss").withZone(ZoneId.systemDefault());

    /** A difference, and whether it was chosen. */
    static final class Row {

        private final Difference difference;
        private final BooleanProperty chosen = new SimpleBooleanProperty();

        private Row(Difference difference) {
            this.difference = difference;
        }

        Difference difference() {
            return difference;
        }

        BooleanProperty chosenProperty() {
            return chosen;
        }
    }

    private final FilesPane files;
    private final FileDialogs dialogs;
    private final Path local;
    private final String remote;
    private final BiConsumer<FolderComparison, List<Difference>> onApply;

    private final ComboBox<Direction> direction = new ComboBox<>();
    private final CheckBox sizeOnly = new CheckBox("Confronta solo le dimensioni");
    private final CheckBox delete = new CheckBox("Elimina ciò che manca nell'origine");
    private final Button compare = button("Confronta", "sync-compare", this::compare);
    private final Button apply = button("Sincronizza", "sync-apply", this::apply);
    private final TableView<Row> table = new TableView<>();
    private final Label placeholder = new Label();
    private final Label summary = new Label();

    private FolderComparison comparison;
    /** Number of the last comparison. Older answers are ignored. */
    private int lastComparison;

    /** @param onApply runs the chosen differences, after the user has confirmed them */
    SyncPane(FilesPane files, FileDialogs dialogs, Path local, String remote,
             BiConsumer<FolderComparison, List<Difference>> onApply, Runnable onClose) {
        super(6);
        this.files = files;
        this.dialogs = dialogs;
        this.local = local;
        this.remote = remote;
        this.onApply = onApply;

        direction.setId("sync-direction");
        direction.getItems().setAll(Direction.UPLOAD, Direction.DOWNLOAD);
        direction.setConverter(new StringConverter<>() {
            @Override
            public String toString(Direction value) {
                return value == Direction.DOWNLOAD ? "Dal server a questo computer" : "Da questo computer al server";
            }

            @Override
            public Direction fromString(String text) {
                throw new UnsupportedOperationException("The list is not editable");
            }
        });
        direction.setValue(Direction.UPLOAD);
        direction.valueProperty().subscribe((_, _) -> clear());
        sizeOnly.setId("sync-size-only");
        sizeOnly.selectedProperty().subscribe((_, _) -> clear());
        delete.setId("sync-delete");
        delete.selectedProperty().subscribe((_, _) -> showRows());

        var title = new Label("Confronta e sincronizza");
        title.getStyleClass().add("side-title");
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        var top = new HBox(6, title, button("Chiudi", "sync-close", onClose));
        top.setAlignment(Pos.CENTER_LEFT);
        var folders = new Label("Questo computer: " + RemoteFile.visible(local.toString())
                + "\nServer: " + RemoteFile.visible(remote));
        folders.setWrapText(true);
        folders.setMinHeight(USE_PREF_SIZE);
        var options = new FlowPane(12, 6, direction, sizeOnly, delete, compare);

        createTable();
        summary.setId("sync-summary");
        summary.setWrapText(true);
        summary.setMinHeight(USE_PREF_SIZE);
        summary.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(summary, Priority.ALWAYS);
        var bottom = new HBox(6, summary, button("Seleziona tutto", "sync-all", () -> choose(true)),
                button("Deseleziona tutto", "sync-none", () -> choose(false)), apply);
        bottom.setAlignment(Pos.CENTER_LEFT);
        getChildren().addAll(top, folders, options, table, bottom);
        clear();
    }

    @Override
    public void requestFocus() {
        compare.requestFocus();
    }

    private void createTable() {
        table.setId("sync-table");
        table.setEditable(true);
        table.setPlaceholder(placeholder);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        VBox.setVgrow(table, Priority.ALWAYS);
        var check = new TableColumn<Row, Boolean>("");
        check.setCellValueFactory(cell -> cell.getValue().chosen);
        check.setCellFactory(CheckBoxTableCell.forTableColumn(check));
        check.setMinWidth(40);
        check.setMaxWidth(40);
        check.setSortable(false);
        table.getColumns().add(check);
        addColumn("Azione", 170, row -> action(row.difference));
        addColumn("Percorso", 260, row ->
                RemoteFile.visible(row.difference.path()) + (row.difference.folder() ? "/" : ""));
        addColumn("Origine", 190, row -> describe(row.difference.source()));
        addColumn("Destinazione", 190, row -> describe(row.difference.target()));
    }

    private void addColumn(String title, double width, Function<Row, String> text) {
        var column = new TableColumn<Row, String>(title);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(text.apply(cell.getValue())));
        column.setEditable(false);
        column.setPrefWidth(width);
        table.getColumns().add(column);
    }

    private static String action(Difference difference) {
        return switch (difference.kind()) {
            case NEW -> difference.folder() ? "Crea la cartella" : "Copia";
            case CHANGED -> "Sostituisci";
            case TARGET_NEWER -> "Sostituisci uno più recente";
            case EXTRA -> "Elimina";
            case CONFLICT -> "Tipi diversi: nessuna azione";
        };
    }

    private static String describe(Optional<FileEntry> entry) {
        return entry.map(found -> found.folder() ? "Cartella"
                : TransferRow.size(found.size()) + ", " + DATE.format(found.modified())).orElse("Manca");
    }

    /** Old results do not match the new options. */
    private void clear() {
        lastComparison++;
        comparison = null;
        compare.setDisable(false);
        table.getItems().clear();
        placeholder.setText("Premi Confronta: per ora non cambia nulla");
        update();
    }

    private void compare() {
        clear();
        int number = lastComparison;
        var chosenDirection = direction.getValue();
        boolean onlySizes = sizeOnly.isSelected();
        compare.setDisable(true);
        placeholder.setText("Confronto in corso…");
        files.request(found -> files.log().get("Confronta cartelle", local + " ↔ " + remote,
                () -> FolderComparison.compare(found, local, remote, chosenDirection, onlySizes)), result -> {
            if (number == lastComparison) {
                comparison = result;
                compare.setDisable(false);
                showRows();
            }
        }, problem -> {
            if (number == lastComparison) {
                clear();
                files.showProblem("Confronto non riuscito: " + problem);
            }
        });
    }

    /** Shows deletions only if they were asked for. Newer files must be chosen one by one. */
    private void showRows() {
        if (comparison == null) {
            return;
        }
        table.getItems().setAll(comparison.differences().stream()
                .filter(difference -> difference.kind() != Kind.EXTRA || delete.isSelected())
                .map(difference -> {
                    var row = new Row(difference);
                    row.chosen.set(EnumSet.of(Kind.NEW, Kind.CHANGED, Kind.EXTRA).contains(difference.kind()));
                    row.chosen.subscribe((_, _) -> {
                        if (difference.kind() == Kind.CONFLICT) {
                            row.chosen.set(false);
                        }
                        update();
                    });
                    return row;
                }).toList());
        placeholder.setText(comparison.differences().isEmpty() ? "Le due cartelle sono uguali"
                : "Ci sono differenze solo nella destinazione, che per ora non si eliminano");
        update();
    }

    /** Files that are newer in the target are only chosen one by one. */
    private void choose(boolean all) {
        table.getItems().forEach(row -> row.chosen.set(all && row.difference.kind() != Kind.CONFLICT
                && (row.chosen.get() || row.difference.kind() != Kind.TARGET_NEWER)));
    }

    private List<Difference> chosen() {
        return table.getItems().stream().filter(row -> row.chosen.get()).map(Row::difference).toList();
    }

    private static long count(List<Difference> differences, Kind kind) {
        return differences.stream().filter(difference -> difference.kind() == kind).count();
    }

    private void update() {
        var chosen = chosen();
        apply.setText("Sincronizza (" + chosen.size() + ")");
        apply.setDisable(chosen.isEmpty());
        summary.setText(comparison == null ? "" : "Differenze: " + comparison.differences().size() + ", di cui "
                + count(comparison.differences(), Kind.EXTRA) + " solo nella destinazione. Uguali: "
                + comparison.equal() + ". Link e file speciali ignorati: " + comparison.ignored());
    }

    private void apply() {
        var chosen = chosen();
        if (comparison == null || chosen.isEmpty()) {
            return;
        }
        boolean upload = comparison.direction() == Direction.UPLOAD;
        var here = "Questo computer: " + RemoteFile.visible(comparison.local().toString());
        var there = "Server: " + RemoteFile.visible(comparison.remote());
        long deletions = count(chosen, Kind.EXTRA);
        long newer = count(chosen, Kind.TARGET_NEWER);
        var question = "Origine\n" + (upload ? here : there) + "\n\nDestinazione, che verrà modificata\n"
                + (upload ? there : here)
                + "\n\nNuovi: " + count(chosen, Kind.NEW)
                + "\nDa sostituire: " + (count(chosen, Kind.CHANGED) + newer)
                + (newer > 0 ? ", di cui più recenti nella destinazione: " + newer : "")
                + "\nDa eliminare definitivamente: " + deletions
                + "\n\nNon si può annullare. Ciò che è cambiato dopo il confronto viene saltato.";
        if (dialogs.confirm(question,
                deletions > 0 ? "Sincronizza ed elimina" : "Sincronizza")) {
            onApply.accept(comparison, chosen);
        }
    }

    private static Button button(String text, String id, Runnable action) {
        var button = new Button(text);
        button.setId(id);
        button.setMinWidth(USE_PREF_SIZE);
        button.setOnAction(_ -> action.run());
        return button;
    }
}
