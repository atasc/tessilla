package app.tessera.ui;

import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

import static javafx.scene.layout.Region.USE_PREF_SIZE;

/**
 * The few components that the forms of the settings and of the dialogs are made of. Sizes and colors
 * are in the style sheets: here there is only what the layout needs. See {@link Icons} for the
 * buttons that show an icon instead of a text.
 */
final class Forms {

    private Forms() {
    }

    /** @param id names the button for the tests, or is an empty string */
    static Button button(String text, String id, Runnable action) {
        var button = new Button(text);
        button.setId(id);
        button.setMinWidth(USE_PREF_SIZE);
        button.setOnAction(_ -> action.run());
        return button;
    }

    /** The buttons of a page, at its bottom right. */
    static HBox buttons(Node... nodes) {
        var row = new HBox(8, spacer());
        row.getChildren().addAll(nodes);
        return row;
    }

    /** Takes the space that the other children of an {@link HBox} do not need. */
    static Region spacer() {
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    /** The heading of a page. */
    static Label title(String text) {
        var title = new Label(text);
        title.getStyleClass().add("page-title");
        return title;
    }

    /** A text over more lines, which keeps the height that all of them need. */
    static Label wrapped(String text) {
        var label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(USE_PREF_SIZE);
        return label;
    }

    /** @param maxWidth where the text goes to the next line, for a label that nothing else bounds */
    static Label wrapped(String text, double maxWidth) {
        var label = wrapped(text);
        label.setMaxWidth(maxWidth);
        return label;
    }

    /** Two columns: the labels as wide as they need, the fields taking the rest. */
    static GridPane form() {
        var form = new GridPane();
        form.getStyleClass().add("form");
        var labels = new ColumnConstraints();
        labels.setMinWidth(USE_PREF_SIZE);
        var fields = new ColumnConstraints();
        fields.setHgrow(Priority.ALWAYS);
        form.getColumnConstraints().addAll(labels, fields);
        return form;
    }

    /** Adds a labelled field at the bottom of a {@link #form()}. */
    static void row(GridPane form, String text, Node field) {
        var label = new Label(text);
        label.setMinWidth(USE_PREF_SIZE);
        label.setLabelFor(field);
        form.addRow(form.getRowCount(), label, field);
    }
}
