package app.tessera.ui;

import app.tessera.ssh.PortForward;
import app.tessera.ssh.PortForwards;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;

/**
 * Shows and changes the ports of an open connection, without changing the saved host. Use on the
 * JavaFX thread only.
 */
final class ForwardsPane extends VBox {

    private static final Logger LOG = LoggerFactory.getLogger(ForwardsPane.class);

    private interface Action {
        void run() throws IOException;
    }

    private final PortForwards forwards;
    private final FileDialogs dialogs;
    private final VBox rows = new VBox();
    private final ForwardForm form = new ForwardForm();
    private final Label message = wrapped("");
    private int running;

    ForwardsPane(PortForwards forwards, FileDialogs dialogs, Runnable onClose) {
        this.forwards = forwards;
        this.dialogs = dialogs;
        var title = new Label("Porte inoltrate");
        title.getStyleClass().add("side-title");
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        var top = new HBox(6, title, button("×", "forwards-close", onClose));
        top.setAlignment(Pos.CENTER_LEFT);

        var scroll = new ScrollPane(rows);
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        message.setId("forwards-message");
        message.getStyleClass().add("problem-text");
        message.managedProperty().bind(message.textProperty().isNotEmpty());
        getChildren().addAll(top,
                wrapped("Le modifiche valgono per questa connessione, anche per gli altri terminali che la "
                        + "usano. L'host salvato non cambia."),
                scroll, form, message, button("Apri porta", "forwards-start", this::add));
        getStyleClass().add("files-pane");
        setMinWidth(0);
        showForwards();
    }

    private void add() {
        message.setText("");
        try {
            var forward = form.toForward();
            if (start(forward)) {
                form.clearPorts();
            }
        } catch (IllegalArgumentException e) {
            message.setText(e.getMessage());
        }
    }

    /** Returns whether it started, which the user can refuse. */
    private boolean start(PortForward forward) {
        if (forward.reachableByOthers() && !dialogs.confirm(
                forward.label() + "\n\nQuesta porta potrebbe essere raggiunta da altri computer. Aprirla?", "Apri")) {
            return false;
        }
        perform(() -> forwards.start(forward));
        return true;
    }

    private void showForwards() {
        rows.getChildren().setAll(forwards.list().stream().map(this::row).toList());
        if (rows.getChildren().isEmpty()) {
            rows.getChildren().add(wrapped("Nessuna porta"));
        }
    }

    private VBox row(PortForwards.Status status) {
        var forward = status.forward();
        var label = wrapped(forward.label());
        label.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(label, Priority.ALWAYS);
        var buttons = new HBox(6, label);
        buttons.setAlignment(Pos.CENTER_LEFT);
        if (!status.active()) {
            buttons.getChildren().add(button("Riprova", null, () -> start(forward)));
        }
        buttons.getChildren().add(button(status.active() ? "Chiudi" : "Togli", null,
                () -> perform(() -> forwards.stop(forward))));

        var row = new VBox(4, buttons);
        row.getStyleClass().add("transfer-row");
        if (!status.active()) {
            row.getStyleClass().add("problem");
            row.getChildren().add(wrapped(status.problem()));
        } else {
            row.getChildren().add(wrapped(forward.reachableByOthers()
                    ? "Attiva, forse raggiungibile da altri computer" : "Attiva"));
        }
        return row;
    }

    /** Runs an action that can wait for the server. */
    private void perform(Action action) {
        message.setText("");
        running++;
        setDisable(true);
        Thread.ofVirtual().name("forwards").start(() -> {
            String problem = "";
            try {
                action.run();
            } catch (IOException | RuntimeException e) {
                LOG.warn("Could not change a port: {}", e.getClass().getSimpleName());
                problem = "Operazione non riuscita: la connessione potrebbe essere chiusa";
            }
            var result = problem;
            Platform.runLater(() -> {
                running--;
                setDisable(running > 0);
                message.setText(result);
                showForwards();
            });
        });
    }

    private static Button button(String text, String id, Runnable action) {
        var button = new Button(text);
        button.setId(id);
        button.setMinWidth(USE_PREF_SIZE);
        button.setOnAction(_ -> action.run());
        return button;
    }

    private static Label wrapped(String text) {
        var label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(USE_PREF_SIZE);
        return label;
    }
}
