package app.tessilla.ui;

import app.tessilla.files.RemoteFile;
import app.tessilla.files.Transfer.ActiveFile;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.HashMap;
import java.util.List;

import static app.tessilla.i18n.Texts.tr;

/**
 * Shows the progress of each file being transferred. A file keeps its line until it ends, and then
 * another one takes it. Free lines keep their space, so the others do not move all the time.
 */
final class ActiveFilesList extends VBox {

    private static final double BAR_WIDTH = 160;
    private static final double SIZE_WIDTH = 150;

    /** One line, for one file at a time. */
    static final class Line extends HBox {

        private final Label name = new Label();
        private final ProgressBar bar = new ProgressBar(0);
        private final Label size = new Label();
        /** The file that is shown, or 0. */
        private long id;

        private Line() {
            super(8);
            name.setMinWidth(0);
            name.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(name, Priority.ALWAYS);
            bar.setPrefWidth(BAR_WIDTH);
            // A long name becomes shorter, so all the bars stay in line.
            bar.setMinWidth(BAR_WIDTH);
            size.setPrefWidth(SIZE_WIDTH);
            size.setMinWidth(USE_PREF_SIZE);
            size.setAlignment(Pos.CENTER_RIGHT);
            setAlignment(Pos.CENTER_LEFT);
            setMinWidth(0);
            getStyleClass().add("active-file");
            getChildren().addAll(name, bar, size);
        }

        private void show(ActiveFile file) {
            id = file.id();
            name.setText(RemoteFile.visible(file.name()));
            bar.setAccessibleText(name.getText());
            // An empty file has nothing to copy, but still takes some time.
            bar.setProgress(file.total() > 0 ? Math.min(1, (double) file.bytes() / file.total()) : 0);
            size.setText(tr("activeFilesList.progress", TransferRow.size(file.bytes()),
                    TransferRow.size(file.total())));
            setVisible(true);
        }

        private void free() {
            id = 0;
            setVisible(false);
        }

        String name() {
            return name.getText();
        }

        double progress() {
            return bar.getProgress();
        }
    }

    ActiveFilesList() {
        super(2);
        setMinWidth(0);
        managedProperty().bind(visibleProperty());
        setVisible(false);
    }

    /** The lines in use. */
    List<Line> lines() {
        return getChildren().stream().map(Line.class::cast).filter(line -> line.id != 0).toList();
    }

    void show(List<ActiveFile> files) {
        var waiting = new HashMap<Long, ActiveFile>();
        files.forEach(file -> waiting.put(file.id(), file));
        for (var node : getChildren()) {
            var line = (Line) node;
            var file = waiting.remove(line.id);
            if (file == null) {
                line.free();
            } else {
                line.show(file);
            }
        }
        // In the order in which they started.
        files.stream().filter(file -> waiting.containsKey(file.id())).forEach(file -> freeLine().show(file));
        setVisible(!getChildren().isEmpty());
    }

    private Line freeLine() {
        for (var node : getChildren()) {
            if (((Line) node).id == 0) {
                return (Line) node;
            }
        }
        var line = new Line();
        getChildren().add(line);
        return line;
    }

    /** Gives back the space of the lines, when the transfer ends. */
    void clear() {
        getChildren().clear();
        setVisible(false);
    }
}
