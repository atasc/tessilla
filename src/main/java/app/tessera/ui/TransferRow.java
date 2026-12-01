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

import java.time.Duration;

/** Shows one transfer. Its state is read regularly, so fast transfers do not slow down the interface. */
final class TransferRow extends VBox {

    private static final String[] UNITS = {"B", "KB", "MB", "GB", "TB"};

    private final Transfer transfer;
    private final ProgressBar bar = new ProgressBar();
    private final Label details = new Label();
    private final ActiveFilesList active = new ActiveFilesList();
    /** Whether the bar above is not enough, which is only so for a single file. */
    private boolean severalFiles;
    private final Button hold = new Button();
    private final Button cancel = new Button("Annulla");
    /** Takes the place of the button that cancels, when the transfer ends. */
    private final Button remove;

    private long startTime;
    private boolean finished;
    private boolean reported;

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
        getChildren().addAll(top, bar, details, active);
        getStyleClass().add("transfer-row");
        show();
    }

    Transfer transfer() {
        return transfer;
    }

    /** Adds something to the text of a transfer that has ended. */
    void addNote(String note) {
        details.setText(details.getText() + " · " + note);
    }

    /**
     * Shows the current state. Returns true only the first time that the transfer is finished, even if
     * it ended before this row was created.
     */
    boolean update() {
        if (reported) {
            return false;
        }
        show();
        reported = finished;
        return finished;
    }

    private void show() {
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
        // Once there is another file, the lines stay until the end.
        severalFiles |= progress.active().size() > 1
                || progress.active().stream().anyMatch(file -> file.total() != progress.total());
        if (finished) {
            active.clear();
        } else if (severalFiles) {
            active.show(progress.active());
        }
        getStyleClass().remove("problem");
        if (progress.state() == Transfer.State.FAILED || !progress.message().isEmpty()) {
            getStyleClass().add("problem");
        }
    }

    private String describe(Progress progress) {
        return switch (progress.state()) {
            case WAITING -> "In attesa";
            case RUNNING -> (progress.file().isEmpty() ? "Preparazione…"
                    : (progress.active().size() < 2 ? RemoteFile.visible(progress.file())
                            : progress.active().size() + " file insieme") + " · " + size(progress.bytes()) + " di "
                    + size(progress.total()) + speed(progress)) + " · " + time(progress.elapsed());
            case DONE -> "Completato: " + size(progress.bytes()) + ", file: " + progress.files() + skipped(progress)
                    + ", tempo: " + time(progress.elapsed());
            case PAUSED -> "In pausa" + completed(progress) + after(progress) + problem(progress);
            case CANCELLED -> "Annullato" + completed(progress) + after(progress) + problem(progress);
            case FAILED -> "Non riuscito" + completed(progress) + after(progress) + problem(progress);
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

    /** Nothing for a transfer that never started. */
    private static String after(Progress progress) {
        return progress.elapsed().isZero() ? "" : ", tempo: " + time(progress.elapsed());
    }

    /** Whole seconds, because more precision would only be distracting. */
    static String time(Duration time) {
        long seconds = time.toSeconds();
        if (seconds < 1) {
            return "meno di 1 s";
        }
        if (seconds < 60) {
            return seconds + " s";
        }
        return seconds < 3600 ? "%d min %02d s".formatted(seconds / 60, seconds % 60)
                : "%d h %02d min %02d s".formatted(seconds / 3600, seconds / 60 % 60, seconds % 60);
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
