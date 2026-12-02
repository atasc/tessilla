package app.tessera.ui;

import app.tessera.settings.EditorSettings;
import app.tessera.settings.EditorSettings.Editor;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.function.Function;

import static app.tessera.i18n.Texts.tr;

/**
 * The editors of remote files, in order of preference, and the options of the internal one. Changes are
 * kept in the form until they are saved. Use on the JavaFX thread only.
 */
public final class EditorsPane extends BorderPane {

    private static final Logger LOG = LoggerFactory.getLogger(EditorsPane.class);

    /** Saves and applies the settings of the editors. */
    @FunctionalInterface
    public interface SaveAction {
        void save(EditorSettings settings) throws IOException;
    }

    private final String automatic = tr("settingsPane.automatic");
    private final ObservableList<Editor> editors = FXCollections.observableArrayList();
    private final TableView<Editor> table = new TableView<>(editors);
    private final Button change;
    private final Button remove;
    private final Button up;
    private final Button down;
    private final CheckBox wrapLines = new CheckBox(tr("editorsPane.wrap"));
    private final TextField tabSize = new TextField();
    private final ComboBox<String> font = new ComboBox<>();
    private final TextField fontSize = new TextField();
    private final Label error = Messages.message(new Label(), Messages.Kind.ERROR);
    private final Label notice = Messages.message(new Label(), Messages.Kind.SUCCESS);
    private final BorderPane listPage = new BorderPane();
    private final SaveAction onSave;
    /** What the form shows if nothing has been changed. */
    private EditorSettings shown;

    /** @param fonts fixed-width fonts to choose from */
    public EditorsPane(EditorSettings current, List<String> fonts, SaveAction onSave) {
        this.onSave = onSave;
        table.setId("editors-table");
        table.getColumns().add(column(tr("editorsPane.editor"), Editor::label));
        table.getColumns().add(column(tr("editorsPane.command"),
                editor -> editor.internal() ? tr("editorsPane.builtIn") : editor.command()));
        table.getColumns().add(column(tr("editorsPane.mask"), Editor::mask));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setPrefHeight(170);
        table.setPlaceholder(new Label(""));
        table.setRowFactory(_ -> {
            var row = new javafx.scene.control.TableRow<Editor>();
            row.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && !row.isEmpty()) {
                    showForm(row.getIndex());
                }
            });
            return row;
        });

        var add = button(tr("editorsPane.add"), "editors-add", () -> showForm(-1));
        change = button(tr("editorsPane.change"), "editors-change", () -> showForm(selectedIndex()));
        remove = button(tr("editorsPane.remove"), "editors-remove", this::removeSelected);
        up = button(tr("editorsPane.up"), "editors-up", () -> move(-1));
        down = button(tr("editorsPane.down"), "editors-down", () -> move(1));
        var listButtons = new HBox(8, add, change, remove, spacer(), up, down);
        table.getSelectionModel().selectedIndexProperty().subscribe(_ -> updateButtons());
        editors.subscribe(this::updateButtons);

        var help = wrapped(tr("editorsPane.help"));
        font.getItems().add(automatic);
        font.getItems().addAll(fonts);
        font.setMaxWidth(Double.MAX_VALUE);
        var internal = form();
        row(internal, "", wrapLines);
        row(internal, tr("editorsPane.tabSize", EditorSettings.MIN_TAB_SIZE, EditorSettings.MAX_TAB_SIZE), tabSize);
        row(internal, tr("settingsPane.font"), font);
        row(internal, tr("settingsPane.fontSize"), fontSize);

        var content = new VBox(12, title(tr("editorsPane.title")), help, table, listButtons,
                title(tr("editorsPane.internal")), internal);
        content.getStyleClass().add("settings-content");
        var scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);

        var buttons = new HBox(8, button(tr("settingsPane.defaults"), "editors-defaults",
                () -> show(EditorSettings.DEFAULT)), spacer(), button(tr("common.save"), "editors-save", this::save));
        buttons.getStyleClass().add("settings-buttons");
        listPage.setCenter(scroll);
        listPage.setBottom(new VBox(8, error, notice, buttons));

        wrapLines.setId("editors-wrap");
        tabSize.setId("editors-tab-size");
        font.setId("editors-font");
        fontSize.setId("editors-font-size");
        error.setId("editors-error");
        notice.setId("editors-notice");
        getStyleClass().add("hosts-pane");
        getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
        setCenter(listPage);
        load(current);
    }

    /** Shows settings saved by something else. */
    public void load(EditorSettings saved) {
        show(saved);
        shown = saved;
    }

    /** Whether the form has changes that are not saved. */
    public boolean isEditing() {
        if (getCenter() != listPage) {
            return true;
        }
        try {
            return !read().equals(shown);
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private void show(EditorSettings settings) {
        error.setText("");
        notice.setText("");
        editors.setAll(settings.editors());
        wrapLines.setSelected(settings.wrapLines());
        tabSize.setText(Integer.toString(settings.tabSize()));
        if (!settings.fontFamily().isEmpty() && !font.getItems().contains(settings.fontFamily())) {
            font.getItems().add(settings.fontFamily());
        }
        font.setValue(settings.fontFamily().isEmpty() ? automatic : settings.fontFamily());
        fontSize.setText(Integer.toString(settings.fontSize()));
        setCenter(listPage);
    }

    private EditorSettings read() {
        return new EditorSettings(editors, wrapLines.isSelected(), number(tabSize, tr("editorsPane.tabField")),
                font.getValue() == null || font.getValue().equals(automatic) ? "" : font.getValue(),
                number(fontSize, tr("settingsPane.fontSizeField")));
    }

    private void save() {
        error.setText("");
        notice.setText("");
        try {
            var edited = read();
            onSave.save(edited);
            shown = edited;
            notice.setText(tr("editorsPane.saved"));
        } catch (IllegalArgumentException e) {
            error.setText(e.getMessage());
        } catch (IOException e) {
            LOG.warn("Could not save the editors", e);
            error.setText(tr("settingsPane.notSaved", e.getMessage()));
        }
    }

    private int selectedIndex() {
        return table.getSelectionModel().getSelectedIndex();
    }

    private void updateButtons() {
        int index = selectedIndex();
        change.setDisable(index < 0);
        remove.setDisable(index < 0 || editors.get(index).internal());
        up.setDisable(index <= 0);
        down.setDisable(index < 0 || index >= editors.size() - 1);
    }

    private void removeSelected() {
        int index = selectedIndex();
        if (index >= 0 && !editors.get(index).internal()) {
            editors.remove(index);
            notice.setText("");
        }
    }

    private void move(int offset) {
        int index = selectedIndex();
        int target = index + offset;
        if (index < 0 || target < 0 || target >= editors.size()) {
            return;
        }
        editors.add(target, editors.remove(index));
        table.getSelectionModel().clearAndSelect(target);
        notice.setText("");
    }

    /** @param index the editor to change, or -1 for a new one */
    private void showForm(int index) {
        if (index >= editors.size()) {
            return;
        }
        var current = index < 0 ? new Editor("", "", "*") : editors.get(index);
        // Only the mask of the internal editor can change.
        boolean internal = index >= 0 && current.internal();
        var name = new TextField(internal ? current.label() : current.name());
        var command = new TextField(internal ? tr("editorsPane.builtIn") : current.command());
        var mask = new TextField(current.mask());
        name.setId("editor-name");
        command.setId("editor-command");
        mask.setId("editor-mask");
        name.setDisable(internal);
        command.setDisable(internal);
        command.setPromptText("code --wait {file}");
        var problem = Messages.message(new Label(), Messages.Kind.ERROR);
        problem.setId("editor-error");

        var fields = form();
        row(fields, tr("common.name"), name);
        row(fields, tr("editorsPane.command"), command);
        row(fields, tr("editorsPane.mask"), mask);
        var ok = button(tr("common.ok"), "editor-ok", () -> {
            try {
                var edited = internal ? new Editor("", "", mask.getText())
                        : new Editor(name.getText(), command.getText(), mask.getText());
                var changed = new java.util.ArrayList<>(editors);
                if (index < 0) {
                    changed.add(edited);
                } else {
                    changed.set(index, edited);
                }
                // Checks the names together.
                new EditorSettings(changed, false, EditorSettings.DEFAULT.tabSize(), "",
                        EditorSettings.DEFAULT.fontSize());
                editors.setAll(changed);
                table.getSelectionModel().clearAndSelect(index < 0 ? editors.size() - 1 : index);
                notice.setText("");
                setCenter(listPage);
                table.requestFocus();
            } catch (IllegalArgumentException e) {
                problem.setText(e.getMessage());
            }
        });
        ok.setDefaultButton(true);
        var cancel = button(tr("common.cancel"), "editor-cancel", () -> setCenter(listPage));
        cancel.setCancelButton(true);
        var page = new VBox(12, title(index < 0 ? tr("editorsPane.newEditor") : tr("editorsPane.changeEditor")),
                fields, wrapped(tr("editorsPane.commandHelp")), wrapped(tr("editorsPane.maskHelp")), problem,
                new HBox(8, spacer(), cancel, ok));
        page.getStyleClass().add("settings-content");
        setCenter(page);
        (internal ? mask : name).requestFocus();
    }

    private static TableColumn<Editor, String> column(String title, Function<Editor, String> value) {
        var column = new TableColumn<Editor, String>(title);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue())));
        column.setSortable(false);
        column.setReorderable(false);
        return column;
    }

    private static int number(TextField field, String name) {
        try {
            return Integer.parseInt(field.getText().strip());
        } catch (NumberFormatException _) {
            throw new IllegalArgumentException(tr("settingsPane.notInteger", name));
        }
    }

    private static GridPane form() {
        var form = new GridPane();
        form.getStyleClass().add("form");
        var labels = new ColumnConstraints();
        labels.setMinWidth(USE_PREF_SIZE);
        var fields = new ColumnConstraints();
        fields.setHgrow(Priority.ALWAYS);
        form.getColumnConstraints().addAll(labels, fields);
        return form;
    }

    private static void row(GridPane form, String text, Node field) {
        var label = new Label(text);
        label.setMinWidth(USE_PREF_SIZE);
        label.setLabelFor(field);
        form.addRow(form.getRowCount(), label, field);
    }

    private static Label title(String text) {
        var title = new Label(text);
        title.getStyleClass().add("page-title");
        return title;
    }

    private static Label wrapped(String text) {
        var label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(Region.USE_PREF_SIZE);
        return label;
    }

    private static Region spacer() {
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    private static Button button(String text, String id, Runnable action) {
        var button = new Button(text);
        button.setId(id);
        button.setMinWidth(USE_PREF_SIZE);
        button.setOnAction(_ -> action.run());
        return button;
    }
}
