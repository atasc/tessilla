package app.tessilla.ui;

import app.tessilla.files.RemoteFile;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.stream.Collectors;

import static app.tessilla.i18n.Texts.tr;

/** Shows a result that cannot be changed, in place of the lists. Esc closes it. */
final class TextPage extends VBox {

    private final TextArea area = new TextArea();

    TextPage(String title, String text, Runnable onClose) {
        super(6);
        // It can contain anything, like characters that change the direction of the text.
        area.setText(text.lines().map(line -> RemoteFile.visible(line.replace('\t', ' ')))
                .collect(Collectors.joining("\n")));
        area.setEditable(false);
        area.setId("page-text");
        area.getStyleClass().add("editor-text");
        VBox.setVgrow(area, Priority.ALWAYS);
        var label = new Label(title);
        label.setId("page-title");
        label.getStyleClass().add("side-title");
        label.setMinWidth(0);
        label.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(label, Priority.ALWAYS);
        var close = new Button(tr("common.close"));
        close.setId("page-close");
        close.setMinWidth(USE_PREF_SIZE);
        close.setOnAction(_ -> onClose.run());
        var bar = new HBox(6, label, close);
        bar.setAlignment(Pos.CENTER_LEFT);
        getChildren().addAll(bar, area);
        addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                event.consume();
                onClose.run();
            }
        });
    }

    @Override
    public void requestFocus() {
        area.requestFocus();
    }
}
