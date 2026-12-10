package app.tessilla.ui;

import app.tessilla.files.RemoteFile;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.OptionalInt;
import java.util.regex.Pattern;

import static app.tessilla.i18n.Texts.tr;

/** Form for the permissions, the owner and the group of some remote files. */
final class AttributeForm extends VBox {

    private static final Pattern NAME = Pattern.compile("(?:[A-Za-z0-9_][A-Za-z0-9_.@-]*\\$?)?");

    private final String[] who =
            {tr("attributeForm.owner"), tr("attributeForm.group"), tr("attributeForm.others")};
    private final String[] what =
            {tr("attributeForm.read"), tr("attributeForm.write"), tr("attributeForm.execute")};
    private final CheckBox change = new CheckBox(tr("attributeForm.change"));
    private final CheckBox[] bits = new CheckBox[9];
    private final TextField octal = new TextField();
    private final TextField owner = new TextField();
    private final TextField group = new TextField();
    private final CheckBox contents = new CheckBox(tr("attributeForm.contents"));
    private boolean updating;

    AttributeForm(List<RemoteFile> files) {
        super(10);
        boolean same = files.stream().map(RemoteFile::permissions).distinct().count() == 1;
        // With different files, the permissions of the first one must not reach the others by mistake.
        change.setSelected(same);
        change.setId("attributes-change");

        var grid = new GridPane(12, 6);
        for (int column = 0; column < what.length; column++) {
            grid.add(new Label(what[column]), column + 1, 0);
        }
        for (int i = 0; i < bits.length; i++) {
            var box = new CheckBox();
            box.setId("attributes-bit-" + i);
            box.setAccessibleText(who[i / 3] + ": " + what[i % 3]);
            box.selectedProperty().subscribe((_, _) -> showOctal());
            bits[i] = box;
            grid.add(box, i % 3 + 1, i / 3 + 1);
        }
        for (int row = 0; row < who.length; row++) {
            grid.add(new Label(who[row]), 0, row + 1);
        }
        octal.setId("attributes-octal");
        octal.setPrefColumnCount(5);
        octal.textProperty().subscribe((_, text) -> showBits(text));
        grid.add(new Label(tr("attributeForm.number")), 0, 4);
        grid.add(octal, 1, 4);
        grid.disableProperty().bind(change.selectedProperty().not());
        octal.setText("%03o".formatted(files.getFirst().permissions()));

        owner.setId("attributes-owner");
        owner.setPromptText(tr("attributeForm.unchanged"));
        group.setId("attributes-group");
        group.setPromptText(tr("attributeForm.unchanged"));
        var names = new GridPane(12, 6);
        names.addRow(0, new Label(tr("attributeForm.owner")), owner);
        names.addRow(1, new Label(tr("attributeForm.group")), group);

        contents.setId("attributes-contents");
        contents.setDisable(files.stream().noneMatch(RemoteFile::folder));
        var note = new Label(tr("attributeForm.note"));
        note.setWrapText(true);
        note.setMaxWidth(420);
        note.setMinHeight(USE_PREF_SIZE);
        getChildren().addAll(change, grid, names, contents, note);
    }

    /** Throws an exception whose message explains what is wrong. */
    AttributeChange toChange() {
        var permissions = OptionalInt.empty();
        if (change.isSelected()) {
            if (!octal.getText().matches("[0-7]{3}")) {
                throw new IllegalArgumentException(tr("attributeForm.digits"));
            }
            permissions = OptionalInt.of(Integer.parseInt(octal.getText(), 8));
        }
        var newOwner = owner.getText().strip();
        var newGroup = group.getText().strip();
        if (!NAME.matcher(newOwner).matches() || !NAME.matcher(newGroup).matches()) {
            throw new IllegalArgumentException(tr("attributeForm.nameInvalid"));
        }
        if (permissions.isEmpty() && newOwner.isEmpty() && newGroup.isEmpty()) {
            throw new IllegalArgumentException(tr("attributeForm.nothing"));
        }
        return new AttributeChange(permissions, newOwner, newGroup, contents.isSelected());
    }

    private void showOctal() {
        if (updating) {
            return;
        }
        int value = 0;
        for (int i = 0; i < bits.length; i++) {
            value |= bits[i].isSelected() ? 0400 >> i : 0;
        }
        updating = true;
        octal.setText("%03o".formatted(value));
        updating = false;
    }

    private void showBits(String text) {
        if (updating || !text.matches("[0-7]{3}")) {
            return;
        }
        int value = Integer.parseInt(text, 8);
        updating = true;
        for (int i = 0; i < bits.length; i++) {
            bits[i].setSelected((value & 0400 >> i) != 0);
        }
        updating = false;
    }
}
