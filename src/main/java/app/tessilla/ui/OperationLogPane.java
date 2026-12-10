package app.tessilla.ui;

import app.tessilla.files.OperationLog;
import app.tessilla.files.OperationLog.Entry;
import app.tessilla.files.OperationLog.Outcome;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.stream.Collectors;

import static app.tessilla.i18n.Texts.tr;

/**
 * Shows the operations on the files, the last one first. Like the transfers, they are read
 * regularly, so many fast operations do not slow down the interface.
 */
final class OperationLogPane extends VBox {

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final Duration UPDATE_INTERVAL = Duration.millis(250);
    private static final double HEIGHT = 220;

    private final OperationLog log;
    private final CheckBox onlyProblems = new CheckBox(tr("operationLogPane.onlyProblems"));
    private final TableView<Entry> table = new TableView<>();
    private final Label placeholder = new Label();
    private final Timeline updates = new Timeline(new KeyFrame(UPDATE_INTERVAL, _ -> update()));
    private long shown = -1;

    OperationLogPane(OperationLog log, Runnable onClose) {
        this(log, tr("operationLogPane.title"), onClose);
    }

    OperationLogPane(OperationLog log, String titleText, Runnable onClose) {
        super(6);
        this.log = log;
        onlyProblems.setId("log-problems");
        onlyProblems.setOnAction(_ -> show());
        var title = new Label(titleText);
        title.getStyleClass().add("side-title");
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var copy = new Button(tr("operationLogPane.copy"));
        copy.setId("log-copy");
        copy.setTooltip(new Tooltip(tr("operationLogPane.copyHelp")));
        copy.setOnAction(_ -> copy());
        var clear = new Button(tr("operationLogPane.clear"));
        clear.setId("log-clear");
        clear.setOnAction(_ -> {
            log.clear();
            show();
        });
        var header = new HBox(8, title, spacer, onlyProblems, copy, clear,
                Icons.button(FontAwesomeSolid.TIMES, "log-close", tr("operationLogPane.close"), onClose));
        header.setAlignment(Pos.CENTER_LEFT);

        table.setId("log-table");
        table.setPlaceholder(placeholder);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        fix(addColumn(tr("operationLogPane.time"), 80, entry -> TIME.format(entry.started())));
        fix(addColumn(tr("operationLogPane.operation"), 180, Entry::action));
        addColumn(tr("operationLogPane.item"), 420, Entry::target);
        fix(addColumn(tr("operationLogPane.duration"), 80, OperationLogPane::duration));
        var outcome = addColumn(tr("operationLogPane.outcome"), 240, OperationLogPane::describe);
        outcome.setCellFactory(_ -> new OutcomeCell());
        table.setRowFactory(_ -> new Row());
        VBox.setVgrow(table, Priority.ALWAYS);
        getChildren().addAll(header, table);
        getStyleClass().add("operation-log");
        setMinHeight(HEIGHT);
        setPrefHeight(HEIGHT);
        updates.setCycleCount(Animation.INDEFINITE);
        setActive(false);
    }

    /** Shows or hides the operations. They are read only while they are shown. */
    void setActive(boolean active) {
        setVisible(active);
        setManaged(active);
        if (active) {
            update();
            updates.play();
        } else {
            updates.stop();
        }
    }

    private void update() {
        if (log.version() != shown) {
            show();
        }
    }

    private void show() {
        // Read first: a change after this is shown the next time.
        shown = log.version();
        placeholder.setText(onlyProblems.isSelected()
                ? tr("operationLogPane.noProblems") : tr("operationLogPane.empty"));
        var selected = table.getSelectionModel().getSelectedItem();
        var entries = log.entries().reversed().stream()
                .filter(entry -> !onlyProblems.isSelected() || entry.outcome() == Outcome.FAILED).toList();
        table.getItems().setAll(entries);
        table.getSelectionModel().clearSelection();
        if (selected != null) {
            // The same operation may have ended in the meantime.
            entries.stream().filter(entry -> entry.number() == selected.number()).findFirst()
                    .ifPresent(table.getSelectionModel()::select);
        }
    }

    private void copy() {
        var content = new ClipboardContent();
        content.putString(List.copyOf(table.getItems()).reversed().stream()
                .map(entry -> String.join("\t", TIME.format(entry.started()), entry.action(), entry.target(),
                        duration(entry), describe(entry)))
                .collect(Collectors.joining("\n")));
        Clipboard.getSystemClipboard().setContent(content);
    }

    private TableColumn<Entry, Entry> addColumn(String title, double width, Function<Entry, String> text) {
        var column = new TableColumn<Entry, Entry>(title);
        column.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue()));
        column.setCellFactory(_ -> new TableCell<>() {
            @Override
            protected void updateItem(Entry entry, boolean empty) {
                super.updateItem(entry, empty);
                // The end of a path is the most useful part.
                setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
                setText(empty || entry == null ? null : text.apply(entry));
            }
        });
        column.setPrefWidth(width);
        column.setSortable(false);
        column.setReorderable(false);
        table.getColumns().add(column);
        return column;
    }

    /** Leaves the rest of the space to the other columns. */
    private static void fix(TableColumn<Entry, Entry> column) {
        column.setMinWidth(column.getPrefWidth());
        column.setMaxWidth(column.getPrefWidth());
    }

    private static String duration(Entry entry) {
        long millis = entry.duration().toMillis();
        return entry.outcome() == Outcome.RUNNING ? ""
                : millis < 1000 ? millis + " ms" : String.format(Locale.getDefault(), "%.1f s", millis / 1000.0);
    }

    private static String describe(Entry entry) {
        var text = switch (entry.outcome()) {
            case RUNNING -> tr("operationLogPane.running");
            case DONE -> tr("operationLogPane.done");
            case SKIPPED -> tr("operationLogPane.skipped");
            case STOPPED -> tr("operationLogPane.stopped");
            case FAILED -> tr("operationLogPane.failed");
        };
        return entry.detail().isEmpty() ? text : text + ": " + entry.detail();
    }

    private static final class OutcomeCell extends TableCell<Entry, Entry> {

        @Override
        protected void updateItem(Entry entry, boolean empty) {
            super.updateItem(entry, empty);
            getStyleClass().removeAll(List.of("log-done", "log-failed"));
            if (empty || entry == null) {
                setText(null);
                setGraphic(null);
                return;
            }
            setText(describe(entry));
            setGraphic(Icons.icon(switch (entry.outcome()) {
                case RUNNING -> FontAwesomeSolid.HOURGLASS_HALF;
                case DONE -> FontAwesomeSolid.CHECK;
                case SKIPPED -> FontAwesomeSolid.FORWARD;
                case STOPPED -> FontAwesomeSolid.BAN;
                case FAILED -> FontAwesomeSolid.EXCLAMATION_TRIANGLE;
            }));
            switch (entry.outcome()) {
                case DONE -> getStyleClass().add("log-done");
                case FAILED -> getStyleClass().add("log-failed");
                default -> { }
            }
        }
    }

    /** Shows the whole text, which may not fit in the columns. */
    private static final class Row extends TableRow<Entry> {

        private final Tooltip tooltip = new Tooltip();

        private Row() {
            tooltip.setWrapText(true);
            tooltip.setMaxWidth(700);
        }

        @Override
        protected void updateItem(Entry entry, boolean empty) {
            super.updateItem(entry, empty);
            if (empty || entry == null) {
                setTooltip(null);
            } else {
                tooltip.setText(entry.action() + (entry.target().isEmpty() ? "" : ": " + entry.target())
                        + "\n" + describe(entry));
                setTooltip(tooltip);
            }
        }
    }
}
