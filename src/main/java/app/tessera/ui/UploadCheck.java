package app.tessera.ui;

import app.tessera.files.TransferQueue;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Takes the place of a transfer row while the server says which files exist, and until the user has
 * decided about them. Without it, a slow answer would look as if nothing had happened.
 */
final class UploadCheck extends VBox {

    private final Set<Path> sources;
    private final String target;
    private final ProgressBar bar = new ProgressBar(ProgressBar.INDETERMINATE_PROGRESS);
    private final Label details = new Label("Controllo dei file già presenti…");
    private final Button cancel = new Button("Annulla");

    UploadCheck(List<Path> sources, String target, Runnable onCancel) {
        this.sources = Set.copyOf(sources);
        this.target = target;
        var title = new Label("Carica: "
                + TransferQueue.describe(sources.stream().map(source -> source.getFileName().toString()).toList()));
        title.setMaxWidth(Double.MAX_VALUE);
        title.setMinWidth(0);
        HBox.setHgrow(title, Priority.ALWAYS);
        cancel.setMinWidth(USE_PREF_SIZE);
        cancel.setOnAction(_ -> onCancel.run());
        var top = new HBox(8, title, cancel);
        top.setAlignment(Pos.CENTER_LEFT);
        bar.setMaxWidth(Double.MAX_VALUE);
        details.setWrapText(true);
        details.setMinHeight(USE_PREF_SIZE);
        getChildren().addAll(top, bar, details);
        getStyleClass().add("upload-check");
    }

    /** Whether it is about the same files, in any order, and the same folder. */
    boolean isFor(List<Path> otherSources, String otherTarget) {
        return target.equals(otherTarget) && sources.equals(Set.copyOf(otherSources));
    }

    /** The server has answered, and now the user must. */
    void waitForUser() {
        cancel.setDisable(true);
        bar.setProgress(0);
        details.setText("In attesa della tua scelta");
    }
}
