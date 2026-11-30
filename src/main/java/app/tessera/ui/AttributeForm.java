package app.tessera.ui;

import app.tessera.files.RemoteFile;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.OptionalInt;
import java.util.regex.Pattern;

/** Form for the permissions, the owner and the group of some remote files. */
final class AttributeForm extends VBox {

    private static final Pattern NAME = Pattern.compile("(?:[A-Za-z0-9_][A-Za-z0-9_.@-]*\\$?)?");
    private static final String[] WHO = {"Proprietario", "Gruppo", "Altri"};
    private static final String[] WHAT = {"Lettura", "Scrittura", "Esecuzione"};

    private final CheckBox change = new CheckBox("Cambia i permessi");
    private final CheckBox[] bits = new CheckBox[9];
    private final TextField octal = new TextField();
    private final TextField owner = new TextField();
    private final TextField group = new TextField();
    private final CheckBox contents = new CheckBox("Cambia anche il contenuto delle cartelle");
    private boolean updating;

    AttributeForm(List<RemoteFile> files) {
        super(10);
        boolean same = files.stream().map(RemoteFile::permissions).distinct().count() == 1;
        // With different files, the permissions of the first one must not reach the others by mistake.
        change.setSelected(same);
        change.setId("attributes-change");

        var grid = new GridPane(12, 6);
        for (int column = 0; column < WHAT.length; column++) {
            grid.add(new Label(WHAT[column]), column + 1, 0);
        }
        for (int i = 0; i < bits.length; i++) {
            var box = new CheckBox();
            box.setId("attributes-bit-" + i);
            box.setAccessibleText(WHO[i / 3] + ": " + WHAT[i % 3]);
            box.selectedProperty().subscribe((_, _) -> showOctal());
            bits[i] = box;
            grid.add(box, i % 3 + 1, i / 3 + 1);
        }
        for (int row = 0; row < WHO.length; row++) {
            grid.add(new Label(WHO[row]), 0, row + 1);
        }
        octal.setId("attributes-octal");
        octal.setPrefColumnCount(5);
        octal.textProperty().subscribe((_, text) -> showBits(text));
        grid.add(new Label("Numero"), 0, 4);
        grid.add(octal, 1, 4);
        grid.disableProperty().bind(change.selectedProperty().not());
        octal.setText("%03o".formatted(files.getFirst().permissions()));

        owner.setId("attributes-owner");
        owner.setPromptText("Non cambiare");
        group.setId("attributes-group");
        group.setPromptText("Non cambiare");
        var names = new GridPane(12, 6);
        names.addRow(0, new Label("Proprietario"), owner);
        names.addRow(1, new Label("Gruppo"), group);

        contents.setId("attributes-contents");
        contents.setDisable(files.stream().noneMatch(RemoteFile::folder));
        var note = new Label("Con il contenuto, le cartelle ricevono anche il permesso di apertura dove c'è la "
                + "lettura. I link non vengono seguiti. Con SFTP, proprietario e gruppo si indicano con il numero.");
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
                throw new IllegalArgumentException("I permessi sono tre cifre da 0 a 7, per esempio 644");
            }
            permissions = OptionalInt.of(Integer.parseInt(octal.getText(), 8));
        }
        var newOwner = owner.getText().strip();
        var newGroup = group.getText().strip();
        if (!NAME.matcher(newOwner).matches() || !NAME.matcher(newGroup).matches()) {
            throw new IllegalArgumentException("Il nome del proprietario o del gruppo non è valido");
        }
        if (permissions.isEmpty() && newOwner.isEmpty() && newGroup.isEmpty()) {
            throw new IllegalArgumentException("Non c'è nulla da cambiare");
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
