package app.tessilla.ui;

import app.tessilla.ssh.PortForward;
import app.tessilla.ssh.PortForward.Kind;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.util.StringConverter;

import static app.tessilla.i18n.Texts.tr;

/** Fields for one forwarded port. The rules are in {@link PortForward}. */
final class ForwardForm extends GridPane {

    private final ComboBox<Kind> kind = new ComboBox<>();
    private final TextField bindHost = new TextField(PortForward.LOOPBACK);
    private final TextField bindPort = new TextField();
    private final TextField targetHost = new TextField(PortForward.LOOPBACK);
    private final TextField targetPort = new TextField();

    ForwardForm() {
        getStyleClass().add("form");
        var grow = new ColumnConstraints();
        grow.setHgrow(Priority.ALWAYS);
        getColumnConstraints().addAll(new ColumnConstraints(), grow);

        kind.getItems().setAll(Kind.values());
        kind.setValue(Kind.LOCAL);
        kind.setConverter(new StringConverter<>() {
            @Override
            public String toString(Kind value) {
                return switch (value) {
                    case LOCAL -> tr("forwardForm.local");
                    case REMOTE -> tr("forwardForm.remote");
                    case DYNAMIC -> tr("forwardForm.dynamic");
                    case null -> "";
                };
            }

            @Override
            public Kind fromString(String text) {
                throw new UnsupportedOperationException("The list is not editable");
            }
        });
        kind.setMaxWidth(Double.MAX_VALUE);
        row(tr("forwardForm.kind"), kind);
        row(tr("forwardForm.listening"), address(bindHost, bindPort));
        var target = address(targetHost, targetPort);
        target.disableProperty().bind(kind.valueProperty().isEqualTo(Kind.DYNAMIC));
        row(tr("forwardForm.target"), target);

        kind.setId("forward-kind");
        bindHost.setId("forward-bind-host");
        bindPort.setId("forward-bind-port");
        targetHost.setId("forward-target-host");
        targetPort.setId("forward-target-port");
    }

    /** Creates the port, or throws an exception whose message explains what is wrong. */
    PortForward toForward() {
        var chosen = kind.getValue();
        return new PortForward(chosen, bindHost.getText(), number(bindPort), targetHost.getText(),
                chosen == Kind.DYNAMIC ? 0 : number(targetPort));
    }

    /** Prepares the form for another port of the same kind. */
    void clearPorts() {
        bindPort.clear();
        targetPort.clear();
    }

    private static int number(TextField field) {
        try {
            return Integer.parseInt(field.getText().strip());
        } catch (NumberFormatException _) {
            throw new IllegalArgumentException(tr("forwardForm.portRange"));
        }
    }

    private static HBox address(TextField host, TextField port) {
        port.setPromptText(tr("common.port"));
        port.setPrefColumnCount(6);
        port.setMinWidth(USE_PREF_SIZE);
        host.setMinWidth(0);
        HBox.setHgrow(host, Priority.ALWAYS);
        return new HBox(6, host, port);
    }

    private void row(String text, Node field) {
        var label = new Label(text);
        label.setMinWidth(USE_PREF_SIZE);
        addRow(getRowCount(), label, field);
    }
}
