package app.tessilla.ui;

import app.tessilla.files.FileAccess;
import app.tessilla.files.FileAccess.Protocol;
import app.tessilla.profile.HostProfile;
import app.tessilla.settings.TerminalColors;
import app.tessilla.ssh.AuthMethod;
import app.tessilla.ssh.PortForward;
import app.tessilla.ssh.SshHost;
import app.tessilla.vault.Credential;
import javafx.collections.FXCollections;
import javafx.geometry.VPos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import static app.tessilla.i18n.Texts.tr;

/**
 * Form for one saved host. The rules are in {@link HostProfile}. With a credential, the host does
 * not use its own login.
 */
final class HostEditor extends GridPane {

    /** @param id credential to use, or null for none */
    private record Choice(UUID id, String label) {
    }

    private final Choice noCredential = new Choice(null, tr("hostEditor.noCredential"));
    private final Supplier<Optional<List<Credential>>> credentials;
    private final ComboBox<Choice> credential = new ComboBox<>();
    private final UUID id;
    private final TextField name = new TextField();
    private final ComboBox<String> group = new ComboBox<>();
    private final TextField host = new TextField();
    private final TextField port = new TextField(Integer.toString(SshHost.DEFAULT_PORT));
    private final TextField user = new TextField();
    private final ComboBox<AuthMethod> auth = new ComboBox<>();
    private final TextField keyFile = new TextField();
    private final ComboBox<HostProfile> jump = new ComboBox<>();
    private final CheckBox reuse = new CheckBox(tr("hostEditor.reuse"));
    private final CheckBox sudoPassword = new CheckBox(tr("hostEditor.sudoPassword"));
    private final TextField startCommand = new TextField();
    private final ComboBox<Protocol> protocol = new ComboBox<>();
    private final TextField fileShell = new TextField();
    private final ListView<PortForward> forwards = new ListView<>();
    private final ForwardForm forwardForm = new ForwardForm();
    private final Label forwardProblem = new Label();
    private final HostColors colors;

    /**
     * @param existing   the host to change, which may not be saved yet, or null for an empty form
     * @param hosts      all the saved hosts
     * @param keyChooser lets the user pick a private key, starting from the one in the form
     * @param credentials   credentials to choose from, or empty while the vault is locked
     * @param onCredentials opens the window that manages the credentials
     * @param customSchemes color schemes made by the user
     */
    HostEditor(HostProfile existing, List<HostProfile> hosts, String defaultUser,
               Function<String, Optional<Path>> keyChooser, Supplier<Optional<List<Credential>>> credentials,
               Runnable onCredentials, List<TerminalColors> customSchemes) {
        this.credentials = credentials;
        colors = new HostColors(existing == null ? null : existing.colors(), customSchemes);
        id = existing == null ? UUID.randomUUID() : existing.id();
        getStyleClass().addAll("form", "host-editor");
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
        jump.setConverter(converter(profile -> profile == null ? tr("hostEditor.noJump") : profile.name()));

        var browse = new Button(tr("common.browse"));
        browse.setMinWidth(USE_PREF_SIZE);
        browse.setOnAction(_ -> keyChooser.apply(keyFile.getText())
                .ifPresent(path -> keyFile.setText(path.toString())));
        HBox.setHgrow(keyFile, Priority.ALWAYS);
        var key = new HBox(8, keyFile, browse);

        credential.setConverter(converter(choice -> choice == null ? "" : choice.label()));
        credential.setMaxWidth(Double.MAX_VALUE);
        // The vault may have been unlocked or changed after this form was opened.
        credential.setOnShowing(_ -> updateCredentials(selectedCredential()));
        updateCredentials(existing == null ? null : existing.credential());
        var manage = new Button(tr("hostEditor.manage"));
        manage.setMinWidth(USE_PREF_SIZE);
        manage.setOnAction(_ -> onCredentials.run());
        HBox.setHgrow(credential, Priority.ALWAYS);
        var usesCredential = credential.valueProperty().map(choice -> choice.id() != null).orElse(false);
        user.disableProperty().bind(usesCredential);
        auth.disableProperty().bind(usesCredential);
        key.disableProperty().bind(usesCredential);

        startCommand.setPromptText(tr("hostEditor.startCommandPrompt"));
        protocol.setItems(FXCollections.observableArrayList(Protocol.values()));
        protocol.setConverter(converter(HostEditor::name));
        protocol.setValue(Protocol.SFTP);
        fileShell.setPromptText(tr("hostEditor.fileShellPrompt"));
        fileShell.disableProperty().bind(protocol.valueProperty().isNotEqualTo(Protocol.SCP));

        user.setText(defaultUser);
        auth.setValue(AuthMethod.AUTO);
        jump.setValue(null);
        reuse.setSelected(true);
        sudoPassword.setSelected(true);
        sudoPassword.setTooltip(new Tooltip(tr("hostEditor.sudoPasswordHelp")));
        if (existing != null) {
            name.setText(existing.name());
            group.getEditor().setText(existing.group());
            host.setText(existing.host());
            port.setText(Integer.toString(existing.port()));
            user.setText(existing.user());
            auth.setValue(existing.auth());
            keyFile.setText(existing.keyFile());
            reuse.setSelected(existing.reuse());
            sudoPassword.setSelected(existing.offersSudoPassword());
            startCommand.setText(existing.startCommand());
            protocol.setValue(existing.files().protocol());
            fileShell.setText(existing.files().shell());
            forwards.getItems().setAll(existing.forwards());
            hosts.stream().filter(other -> other.id().equals(existing.jump())).findFirst().ifPresent(jump::setValue);
        }

        addRow(tr("common.name"), name);
        addRow(tr("hostEditor.group"), group);
        addRow(tr("hostEditor.host"), host);
        addRow(tr("common.port"), port);
        addRow(tr("hostEditor.credential"), new HBox(8, credential, manage));
        addRow(tr("common.user"), user);
        addRow(tr("hostEditor.auth"), auth);
        addRow(tr("hostEditor.key"), key);
        addRow(tr("hostEditor.jump"), jump);
        addRow("", reuse);
        addRow("", sudoPassword);
        addRow(tr("hostEditor.startCommand"), tr("hostEditor.startCommandHelp"), startCommand);
        addRow(tr("hostEditor.protocol"), protocol);
        addRow(tr("hostEditor.fileShell"), tr("hostEditor.fileShellHelp"), fileShell);
        addRow(tr("hostEditor.forwards"), forwardEditor());
        startCommand.setId("host-start-command");
        protocol.setId("host-protocol");
        fileShell.setId("host-file-shell");
        credential.setId("host-credential");
        name.setId("host-name");
        group.setId("host-group");
        host.setId("host-address");
        port.setId("host-port");
        user.setId("host-user");
        keyFile.setId("host-key");
        reuse.setId("host-reuse");
        sudoPassword.setId("host-sudo-password");
        jump.setId("host-jump");
        auth.setId("host-auth");
    }

    /** Creates the profile, or throws an exception whose message explains what is wrong. */
    HostProfile toProfile() {
        int number;
        try {
            number = Integer.parseInt(port.getText().strip());
        } catch (NumberFormatException _) {
            throw new IllegalArgumentException(tr("hostEditor.portRange"));
        }
        var selectedJump = jump.getValue();
        return new HostProfile(id, name.getText(), group.getEditor().getText(), host.getText(), number,
                user.getText(), auth.getValue(), keyFile.getText(), selectedJump == null ? null : selectedJump.id(),
                selectedCredential(), List.copyOf(forwards.getItems()), reuse.isSelected(),
                new FileAccess(protocol.getValue(), fileShell.getText()), startCommand.getText(),
                colors.chosen(), sudoPassword.isSelected());
    }

    /** The part of the form that chooses the colors, which is not shown with the other fields. */
    Node colors() {
        return colors;
    }

    private Node forwardEditor() {
        forwards.setId("host-forwards");
        forwards.setPrefHeight(90);
        forwards.setPlaceholder(new Label(tr("hostEditor.noForwards")));
        forwards.setCellFactory(_ -> new ListCell<>() {
            @Override
            protected void updateItem(PortForward forward, boolean empty) {
                super.updateItem(forward, empty);
                setText(empty || forward == null ? null : forward.reachableByOthers()
                        ? tr("hostEditor.reachable", forward.label()) : forward.label());
            }
        });
        var add = new Button(tr("hostEditor.addForward"));
        add.setId("forward-add");
        add.setOnAction(_ -> addForward());
        var remove = new Button(tr("hostEditor.removeForward"));
        remove.setId("forward-remove");
        remove.disableProperty().bind(forwards.getSelectionModel().selectedItemProperty().isNull());
        remove.setOnAction(_ -> forwards.getItems().remove(forwards.getSelectionModel().getSelectedItem()));
        forwardProblem.setId("forward-problem");
        Messages.message(forwardProblem, Messages.Kind.ERROR);
        return new VBox(8, forwards, forwardForm, forwardProblem, new HBox(8, add, remove));
    }

    private void addForward() {
        forwardProblem.setText("");
        try {
            var forward = forwardForm.toForward();
            if (forwards.getItems().contains(forward)) {
                throw new IllegalArgumentException(tr("hostEditor.repeatedForward"));
            }
            forwards.getItems().add(forward);
            forwardForm.clearPorts();
        } catch (IllegalArgumentException e) {
            forwardProblem.setText(e.getMessage());
        }
    }

    private UUID selectedCredential() {
        return credential.getValue() == null ? null : credential.getValue().id();
    }

    private void updateCredentials(UUID selected) {
        var available = credentials.get();
        var choices = new ArrayList<Choice>();
        choices.add(noCredential);
        available.orElse(List.of()).forEach(item ->
                choices.add(new Choice(item.id(), item.name() + " (" + item.user() + ")")));
        var current = choices.stream().filter(choice -> Objects.equals(choice.id(), selected)).findFirst();
        if (current.isEmpty()) {
            // Keep the current choice, even when its name is not known.
            choices.add(new Choice(selected, available.isPresent()
                    ? tr("hostEditor.deletedCredential") : tr("hostEditor.lockedCredential")));
        }
        credential.getItems().setAll(choices);
        credential.setValue(current.orElseGet(choices::getLast));
    }

    void focusFirst() {
        name.requestFocus();
    }

    /** Like {@link #addRow(String, Node)}, with a question mark that explains the field. */
    private void addRow(String text, String help, Node field) {
        addRow(Forms.beside(Forms.label(text, field), help), field);
    }

    private void addRow(String text, Node field) {
        addRow(Forms.label(text, field), field);
    }

    private void addRow(Region label, Node field) {
        // Beside a tall field, a centered label could be out of sight.
        setValignment(label, field instanceof VBox ? VPos.TOP : VPos.CENTER);
        addRow(getRowCount(), label, field);
    }

    private static ColumnConstraints grow() {
        var column = new ColumnConstraints();
        column.setHgrow(Priority.ALWAYS);
        return column;
    }

    private static String name(AuthMethod method) {
        return switch (method) {
            case AUTO -> tr("hostEditor.automatic");
            case AGENT -> tr("hostEditor.agent");
            case KEY -> tr("hostEditor.key");
            case KEYBOARD_INTERACTIVE -> tr("hostEditor.interactive");
            case PASSWORD -> tr("common.password");
            case null -> "";
        };
    }

    private static String name(Protocol protocol) {
        return switch (protocol) {
            case SFTP -> "SFTP";
            case SCP -> tr("hostEditor.scp");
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
