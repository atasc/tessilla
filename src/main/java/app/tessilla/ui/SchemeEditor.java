package app.tessilla.ui;

import app.tessilla.settings.TerminalColors;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;

import java.util.ArrayList;
import java.util.List;

import static app.tessilla.i18n.Texts.tr;

/** Form for one color scheme, with a preview that follows the changes. */
final class SchemeEditor extends VBox {

    private final List<String> names = List.of(
            tr("schemeEditor.black"), tr("schemeEditor.red"), tr("schemeEditor.green"), tr("schemeEditor.yellow"),
            tr("schemeEditor.blue"), tr("schemeEditor.magenta"), tr("schemeEditor.cyan"), tr("schemeEditor.white"));

    private final TextField name = new TextField();
    private final SchemePreview preview = new SchemePreview();
    /** In the order of {@link TerminalColors#all}. */
    private final List<ColorPicker> pickers = new ArrayList<>();

    SchemeEditor(TerminalColors start, String startName) {
        super(8);
        name.setId("scheme-name");
        name.setText(startName);
        var values = start.all().toList();
        var form = new GridPane(12, 8);
        form.getStyleClass().add("form");
        form.add(label(tr("common.name"), name), 0, 0);
        form.add(name, 1, 0, 3, 1);
        GridPane.setHgrow(name, Priority.ALWAYS);
        add(form, tr("schemeEditor.text"), values.get(0), 0, 1);
        add(form, tr("schemeEditor.background"), values.get(1), 2, 1);
        add(form, tr("schemeEditor.cursor"), values.get(2), 0, 2);
        form.add(new Label(tr("schemeEditor.normalColors")), 0, 3, 2, 1);
        form.add(new Label(tr("schemeEditor.brightColors")), 2, 3, 2, 1);
        for (int i = 0; i < TerminalColors.COLORS; i++) {
            add(form, names.get(i % 8), values.get(3 + i), i / 8 * 2, 4 + i % 8);
        }
        var scroll = new ScrollPane(form);
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        getChildren().addAll(preview, scroll);
        showPreview();
    }

    void focusFirst() {
        applyCss();
        name.requestFocus();
        name.selectAll();
    }

    /** Creates the scheme, or throws an exception whose message explains what is wrong. */
    TerminalColors toColors() {
        return colors(name.getText());
    }

    private TerminalColors colors(String text) {
        var values = pickers.stream().map(picker -> hex(picker.getValue())).toList();
        return new TerminalColors(text, values.get(0), values.get(1), values.get(2), values.subList(3, values.size()));
    }

    private void showPreview() {
        // The name is not shown, and it may still be empty.
        preview.show(colors("Anteprima"));
    }

    private void add(GridPane form, String text, String value, int column, int row) {
        var picker = new ColorPicker(Color.web(value));
        picker.setId("scheme-color-" + pickers.size());
        picker.setMinWidth(USE_PREF_SIZE);
        picker.setOnAction(_ -> showPreview());
        pickers.add(picker);
        form.add(label(text, picker), column, row);
        form.add(picker, column + 1, row);
    }

    private static Label label(String text, javafx.scene.Node field) {
        var label = new Label(text);
        label.setMinWidth(USE_PREF_SIZE);
        label.setLabelFor(field);
        return label;
    }

    /** Terminals do not support transparent colors, so the opacity is ignored. */
    static String hex(Color color) {
        return "#%02x%02x%02x".formatted(Math.round(color.getRed() * 255), Math.round(color.getGreen() * 255),
                Math.round(color.getBlue() * 255));
    }
}
