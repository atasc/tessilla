package app.tessilla.ui;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import static app.tessilla.i18n.Texts.tr;

/** Shows something that takes time among the transfers, and can be cancelled. */
class TaskRow extends VBox {

    private final ProgressBar bar = new ProgressBar(ProgressBar.INDETERMINATE_PROGRESS);
    private final Label details;
    private final Button cancel = new Button(tr("common.cancel"));

    TaskRow(String text, String details, Runnable onCancel) {
        this.details = new Label(details);
        var title = new Label(text);
        title.setMaxWidth(Double.MAX_VALUE);
        title.setMinWidth(0);
        HBox.setHgrow(title, Priority.ALWAYS);
        cancel.setMinWidth(USE_PREF_SIZE);
        cancel.setOnAction(_ -> onCancel.run());
        var top = new HBox(8, title, cancel);
        top.setAlignment(Pos.CENTER_LEFT);
        bar.setMaxWidth(Double.MAX_VALUE);
        this.details.setWrapText(true);
        this.details.setMinHeight(USE_PREF_SIZE);
        getChildren().addAll(top, bar, this.details);
        getStyleClass().add("task-row");
    }

    /** Now something else is needed, and it cannot be cancelled here. */
    void pause(String text) {
        cancel.setDisable(true);
        bar.setProgress(0);
        details.setText(text);
    }
}
