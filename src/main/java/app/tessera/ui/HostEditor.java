package app.tessera.ui;

import app.tessera.profile.HostProfile;
import app.tessera.ssh.AuthMethod;
import app.tessera.ssh.SshHost;
import javafx.collections.FXCollections;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.util.StringConverter;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/** Form for one saved host. The rules are in {@link HostProfile}. */
final class HostEditor extends GridPane {

    private final UUID id;
    private final TextField name = new TextField();
    private final ComboBox<String> group = new ComboBox<>();
    private final TextField host = new TextField();
    private final TextField port = new TextField(Integer.toString(SshHost.DEFAULT_PORT));
    private final TextField user = new TextField();
    private final ComboBox<AuthMethod> auth = new ComboBox<>();
    private final TextField keyFile = new TextField();
    private final ComboBox<HostProfile> jump = new ComboBox<>();

    /**
     * @param existing   the host to change, or null to create one
     * @param hosts      all the saved hosts
     * @param keyChooser lets the user pick a private key
     */
    HostEditor(HostProfile existing, List<HostProfile> hosts, String defaultUser,
               Supplier<Optional<Path>> keyChooser) {
        id = existing == null ? UUID.randomUUID() : existing.id();
        getStyleClass().add("host-editor");
        getColumnConstraints().addAll(new ColumnConstraints(), grow());

        group.setEditable(true);
        group.setMaxWidth(Double.MAX_VALUE);
        group.setItems(FXCollections.observableArrayList(hosts.stream().map(HostProfile::group)
                .filter(text -> !text.isEmpty()).distinct().toList()));
        auth.setItems(FXCollections.observableArrayList(AuthMethod.values()));
        auth.setConverter(converter(HostEditor::name));
        var jumps = new ArrayList<HostProfile>();
        jumps.add(null);
        hosts.stream().filter(other -> !other.id().equals(id) && other.jump() == null).forEach(jumps::add);
        jump.setItems(FXCollections.observableArrayList(jumps));
        jump.setConverter(converter(profile -> profile == null ? "Nessuno" : profile.name()));

        var browse = new Button("Sfoglia…");
        browse.setMinWidth(USE_PREF_SIZE);
        browse.setOnAction(_ -> keyChooser.get().ifPresent(path -> keyFile.setText(path.toString())));
        HBox.setHgrow(keyFile, Priority.ALWAYS);
        var key = new HBox(8, keyFile, browse);

        user.setText(defaultUser);
        auth.setValue(AuthMethod.AUTO);
        jump.setValue(null);
        if (existing != null) {
            name.setText(existing.name());
            group.getEditor().setText(existing.group());
            host.setText(existing.host());
            port.setText(Integer.toString(existing.port()));
            user.setText(existing.user());
            auth.setValue(existing.auth());
            keyFile.setText(existing.keyFile());
            hosts.stream().filter(other -> other.id().equals(existing.jump())).findFirst().ifPresent(jump::setValue);
        }

        addRow("Nome", name);
        addRow("Gruppo", group);
        addRow("Host", host);
        addRow("Porta", port);
        addRow("Utente", user);
        addRow("Autenticazione", auth);
        addRow("Chiave privata", key);
        addRow("Jump host", jump);
        name.setId("host-name");
        group.setId("host-group");
        host.setId("host-address");
        port.setId("host-port");
        user.setId("host-user");
        keyFile.setId("host-key");
        jump.setId("host-jump");
        auth.setId("host-auth");
    }

    /** Creates the profile, or throws an exception whose message explains what is wrong. */
    HostProfile toProfile() {
        int number;
        try {
            number = Integer.parseInt(port.getText().strip());
        } catch (NumberFormatException _) {
            throw new IllegalArgumentException("La porta deve essere tra 1 e 65535");
        }
        var selectedJump = jump.getValue();
        return new HostProfile(id, name.getText(), group.getEditor().getText(), host.getText(), number,
                user.getText(), auth.getValue(), keyFile.getText(), selectedJump == null ? null : selectedJump.id());
    }

    void focusFirst() {
        name.requestFocus();
    }

    private void addRow(String text, Node field) {
        var label = new Label(text);
        label.setMinWidth(USE_PREF_SIZE);
        label.setLabelFor(field);
        addRow(getRowCount(), label, field);
    }

    private static ColumnConstraints grow() {
        var column = new ColumnConstraints();
        column.setHgrow(Priority.ALWAYS);
        return column;
    }

    private static String name(AuthMethod method) {
        return switch (method) {
            case AUTO -> "Automatica";
            case AGENT -> "Agent SSH";
            case KEY -> "Chiave privata";
            case KEYBOARD_INTERACTIVE -> "Interattiva (codici e MFA)";
            case PASSWORD -> "Password";
            case null -> "";
        };
    }

    private static <T> StringConverter<T> converter(Function<T, String> text) {
        return new StringConverter<>() {
            @Override
            public String toString(T value) {
                return text.apply(value);
            }

            @Override
            public T fromString(String value) {
                throw new UnsupportedOperationException("The list is not editable");
            }
        };
    }
}
