package app.tessilla.ui;

import app.tessilla.ssh.PortForward;
import app.tessilla.ssh.PortForwards;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;

import static app.tessilla.i18n.Texts.tr;
import static app.tessilla.ui.Forms.button;
import static app.tessilla.ui.Forms.wrapped;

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
        var title = new Label(tr("forwardsPane.title"));
        title.getStyleClass().add("forwards-title");

        var scroll = new ScrollPane(rows);
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        message.setId("forwards-message");
        Messages.message(message, Messages.Kind.ERROR);
        // In a window of its own the frame already closes it, but a button says so and can be
        // reached from the keyboard.
        var close = button(tr("common.close"), "forwards-close", onClose);
        close.setCancelButton(true);
        var buttons = new HBox(8, Forms.spacer(),
                button(tr("forwardsPane.open"), "forwards-start", this::add), close);
        buttons.setAlignment(Pos.CENTER_LEFT);
        getChildren().addAll(title,
                wrapped(tr("forwardsPane.help")),
                scroll, form, message, buttons);
        getStyleClass().add("forwards-pane");
        // Its own window does not share the sheets of the one with the terminals.
        getStylesheets().add(TerminalPane.class.getResource("terminal-pane.css").toExternalForm());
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
                tr("forwardsPane.confirmReachable", forward.label()), tr("forwardsPane.confirmOpen"))) {
            return false;
        }
        perform(() -> forwards.start(forward));
        return true;
    }

    private void showForwards() {
        rows.getChildren().setAll(forwards.list().stream().map(this::row).toList());
        if (rows.getChildren().isEmpty()) {
            rows.getChildren().add(wrapped(tr("forwardsPane.none")));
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
            buttons.getChildren().add(button(tr("forwardsPane.retry"), null, () -> start(forward)));
        }
        buttons.getChildren().add(button(status.active() ? tr("common.close") : tr("forwardsPane.remove"), null,
                () -> perform(() -> forwards.stop(forward))));

        var row = new VBox(4, buttons);
        row.getStyleClass().add("transfer-row");
        if (!status.active()) {
            row.getStyleClass().add("problem");
            row.getChildren().add(wrapped(status.problem()));
        } else {
            row.getChildren().add(wrapped(forward.reachableByOthers()
                    ? tr("forwardsPane.activeReachable") : tr("forwardsPane.active")));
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
                problem = tr("forwardsPane.failed");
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
}
