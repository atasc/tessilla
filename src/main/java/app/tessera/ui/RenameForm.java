package app.tessera.ui;

import app.tessera.files.BatchRename;
import app.tessera.files.RemoteFile;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.Collection;
import java.util.List;

/** Form to rename several files together. It always shows what would happen. */
final class RenameForm extends VBox {

    private final List<String> names;
    private final Collection<String> all;
    private final TextField find = new TextField();
    private final TextField replacement = new TextField();
    private final CheckBox regex = new CheckBox("Espressione regolare ($1 indica il primo gruppo)");
    private final CheckBox ignoreCase = new CheckBox("Ignora maiuscole e minuscole");
    private final ListView<String> preview = new ListView<>();
    private final Label status = new Label();
    private final SimpleBooleanProperty valid = new SimpleBooleanProperty();

    /**
     * @param names those to change
     * @param all   every name in the folder
     */
    RenameForm(List<String> names, Collection<String> all) {
        super(10);
        this.names = names;
        this.all = all;
        find.setId("rename-find");
        replacement.setId("rename-replacement");
        regex.setId("rename-regex");
        ignoreCase.setId("rename-ignore-case");
        preview.setId("rename-preview");
        preview.setPrefSize(560, 260);
        VBox.setVgrow(preview, Priority.ALWAYS);
        status.setId("rename-status");
        status.setWrapText(true);
        status.setMinHeight(USE_PREF_SIZE);
        var fields = new GridPane(12, 6);
        fields.addRow(0, new Label("Trova"), find);
        fields.addRow(1, new Label("Sostituisci con"), replacement);
        GridPane.setHgrow(find, Priority.ALWAYS);
        GridPane.setHgrow(replacement, Priority.ALWAYS);
        getChildren().addAll(fields, regex, ignoreCase, preview, status);
        find.textProperty().subscribe((_, _) -> update());
        replacement.textProperty().subscribe((_, _) -> update());
        regex.selectedProperty().subscribe((_, _) -> update());
        ignoreCase.selectedProperty().subscribe((_, _) -> update());
        update();
    }

    /** Whether something changes, and nothing is wrong. */
    BooleanBinding valid() {
        return Bindings.createBooleanBinding(valid::get, valid);
    }

    BatchRename toRule() {
        return new BatchRename(find.getText(), replacement.getText(), regex.isSelected(), ignoreCase.isSelected());
    }

    private void update() {
        try {
            var changes = toRule().preview(names, all);
            preview.getItems().setAll(changes.stream().map(RenameForm::describe).toList());
            long changed = changes.stream().filter(BatchRename.Change::changes).count();
            long wrong = changes.stream().filter(change -> !change.problem().isEmpty()).count();
            valid.set(changed > 0 && wrong == 0);
            status.setText(wrong > 0 ? "Nomi da correggere: " + wrong : "File da rinominare: " + changed);
        } catch (IllegalArgumentException e) {
            valid.set(false);
            status.setText(e.getMessage());
        }
    }

    private static String describe(BatchRename.Change change) {
        var before = RemoteFile.visible(change.before());
        return !change.changes() ? before + "  (resta così)"
                : before + " → " + RemoteFile.visible(change.after())
                        + (change.problem().isEmpty() ? "" : "  ⚠ " + change.problem());
    }
}
