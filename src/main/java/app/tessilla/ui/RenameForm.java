package app.tessilla.ui;

import app.tessilla.files.BatchRename;
import app.tessilla.files.RemoteFile;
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

import static app.tessilla.i18n.Texts.tr;

/** Form to rename several files together. It always shows what would happen. */
final class RenameForm extends VBox {

    private final List<String> names;
    private final Collection<String> all;
    private final TextField find = new TextField();
    private final TextField replacement = new TextField();
    private final CheckBox regex = new CheckBox(tr("renameForm.regex"));
    private final CheckBox ignoreCase = new CheckBox(tr("renameForm.ignoreCase"));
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
        Messages.message(status, Messages.Kind.INFO);
        var fields = new GridPane(12, 6);
        fields.addRow(0, new Label(tr("renameForm.find")), find);
        fields.addRow(1, new Label(tr("renameForm.replacement")), replacement);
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
            Messages.show(status, wrong > 0 ? Messages.Kind.ERROR : Messages.Kind.INFO,
                    wrong > 0 ? tr("renameForm.wrong", wrong) : tr("renameForm.changed", changed));
        } catch (IllegalArgumentException e) {
            valid.set(false);
            Messages.show(status, Messages.Kind.ERROR, e.getMessage());
        }
    }

    private static String describe(BatchRename.Change change) {
        var before = RemoteFile.visible(change.before());
        return !change.changes() ? tr("renameForm.same", before)
                : before + " → " + RemoteFile.visible(change.after())
                        + (change.problem().isEmpty() ? "" : "  ⚠ " + change.problem());
    }
}
