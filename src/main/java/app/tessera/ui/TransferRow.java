package app.tessera.ui;

import app.tessera.files.RemoteFile;
import app.tessera.files.Transfer;
import app.tessera.files.Transfer.Direction;
import app.tessera.files.Transfer.Progress;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.util.stream.Collectors;

/** Shows one transfer. Its state is read regularly, so fast transfers do not slow down the interface. */
final class TransferRow extends VBox {

    private static final String[] UNITS = {"B", "KB", "MB", "GB", "TB"};

    private final Transfer transfer;
    private final ProgressBar bar = new ProgressBar();
    private final Label details = new Label();
    /** The names of the files, when there are more than one at the same time. */
    private final Label active = new Label();
    private final Button hold = new Button();
    private final Button cancel = new Button("Annulla");
    /** Takes the place of the button that cancels, when the transfer ends. */
    private final Button remove;

    private long startTime;
    private boolean finished;

    /** What the buttons do. */
    interface Actions {

        void pause(Transfer transfer);

        void resume(TransferRow row);

        void cancel(Transfer transfer);

        void remove(TransferRow row);
    }

    TransferRow(Transfer transfer, Actions actions) {
        this.transfer = transfer;
        hold.setMinWidth(USE_PREF_SIZE);
        hold.managedProperty().bind(hold.visibleProperty());
        hold.setOnAction(_ -> {
            if (finished) {
                actions.resume(this);
            } else {
                actions.pause(transfer);
            }
        });
        var title = new Label((transfer.direction() == Direction.UPLOAD ? "Carica: " : "Scarica: ") + transfer.name());
        title.setMaxWidth(Double.MAX_VALUE);
        title.setMinWidth(0);
        HBox.setHgrow(title, Priority.ALWAYS);
        cancel.setMinWidth(USE_PREF_SIZE);
        cancel.managedProperty().bind(cancel.visibleProperty());
        cancel.setOnAction(_ -> actions.cancel(transfer));
        remove = Icons.button(FontAwesomeSolid.TIMES, "transfer-remove", "", () -> actions.remove(this));
        remove.managedProperty().bind(remove.visibleProperty());
        var top = new HBox(8, title, hold, cancel, remove);
        top.setAlignment(Pos.CENTER_LEFT);
        bar.setMaxWidth(Double.MAX_VALUE);
        details.setWrapText(true);
        details.setMinHeight(USE_PREF_SIZE);
        active.setId("transfer-active");
        active.setMinWidth(0);
        active.setMaxWidth(Double.MAX_VALUE);
        active.managedProperty().bind(active.textProperty().isNotEmpty());
        getChildren().addAll(top, bar, details, active);
        getStyleClass().add("transfer-row");
        update();
    }

    Transfer transfer() {
        return transfer;
    }

    /** Shows the current state. Returns true only the first time that the transfer is finished. */
    boolean update() {
        if (finished) {
            return false;
        }
        var progress = transfer.progress();
        finished = progress.finished();
        cancel.setVisible(!finished);
        remove.setVisible(finished);
        var removal = progress.canResume() ? "Togli dall'elenco ed elimina i file incompleti" : "Togli dall'elenco";
        remove.getTooltip().setText(removal);
        remove.setAccessibleText(removal);
        hold.setText(finished ? "Riprendi" : "Pausa");
        hold.setVisible(!finished || progress.canResume());
        bar.setProgress(progress.state() == Transfer.State.DONE ? 1
                : progress.total() > 0 ? Math.min(1, (double) progress.bytes() / progress.total())
                : finished || progress.state() == Transfer.State.WAITING ? 0 : ProgressBar.INDETERMINATE_PROGRESS);
        details.setText(describe(progress));
        active.setText(progress.active().size() < 2 ? "" : progress.active().stream()
                .map(RemoteFile::visible).collect(Collectors.joining(", ")));
        getStyleClass().remove("problem");
        if (progress.state() == Transfer.State.FAILED || !progress.message().isEmpty()) {
            getStyleClass().add("problem");
        }
        return finished;
    }

    private String describe(Progress progress) {
        return switch (progress.state()) {
            case WAITING -> "In attesa";
            case RUNNING -> progress.file().isEmpty() ? "Preparazione…"
                    : (progress.active().size() < 2 ? RemoteFile.visible(progress.file())
                            : progress.active().size() + " file insieme") + " · " + size(progress.bytes()) + " di "
                    + size(progress.total()) + speed(progress);
            case DONE -> "Completato: " + size(progress.bytes()) + ", file: " + progress.files() + skipped(progress);
            case PAUSED -> "In pausa" + completed(progress) + problem(progress);
            case CANCELLED -> "Annullato" + completed(progress) + problem(progress);
            case FAILED -> "Non riuscito" + completed(progress) + problem(progress);
        };
    }

    private String speed(Progress progress) {
        // The time spent waiting for other transfers does not count.
        if (startTime == 0) {
            startTime = System.nanoTime();
        }
        double seconds = (System.nanoTime() - startTime) / 1e9;
        return seconds < 1 ? "" : " · " + size((long) ((progress.bytes() - progress.reused()) / seconds)) + "/s";
    }

    private static String skipped(Progress progress) {
        return progress.skipped() == 0 ? "" : ", saltati: " + progress.skipped();
    }

    private static String completed(Progress progress) {
        return progress.files() == 0 ? "" : " (file completati: " + progress.files() + ")";
    }

    private static String problem(Progress progress) {
        return progress.message().isEmpty() ? "" : ": " + progress.message();
    }

    static String size(long bytes) {
        double value = bytes;
        int unit = 0;
        while (value >= 1024 && unit < UNITS.length - 1) {
            value /= 1024;
            unit++;
        }
        return unit == 0 ? bytes + " B" : "%.1f %s".formatted(value, UNITS[unit]);
    }
}
