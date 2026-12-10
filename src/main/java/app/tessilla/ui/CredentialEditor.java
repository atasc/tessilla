package app.tessilla.ui;

import app.tessilla.ssh.SshKeys;
import app.tessilla.vault.Credential;
import app.tessilla.vault.Credential.KeyCredential;
import app.tessilla.vault.Credential.PasswordCredential;
import app.tessilla.vault.Secret;
import javafx.beans.value.ObservableBooleanValue;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

import static app.tessilla.i18n.Texts.tr;

/** Form for one credential. Saved secrets are never shown: an empty field keeps the saved one. */
final class CredentialEditor extends GridPane {

    private final String passwordType = tr("common.password");
    private final String keyType = tr("credentialEditor.privateKey");

    private final Credential existing;
    /** Whether the form makes a new credential from {@link #existing}. */
    private final boolean copy;
    private final TextField name = new TextField();
    private final ComboBox<String> type = new ComboBox<>();
    private final TextField user = new TextField();
    private final PasswordField password = new PasswordField();
    private final TextField keyFile = new TextField();
    private final PasswordField passphrase = new PasswordField();
    private final CheckBox withoutPassphrase = new CheckBox(tr("credentialEditor.noPassphrase"));

    /**
     * The key pair to make: where, and with which passphrase.
     *
     * @param passphrase empty for a key without one
     */
    record NewKey(Path file, Secret passphrase) {
    }

    /** @param existing the credential to change, or null to create one */
    CredentialEditor(Credential existing, String defaultUser, Function<String, Optional<Path>> keyChooser) {
        this(existing, null, defaultUser, keyChooser, null);
    }

    /**
     * @param existing the credential to change or to copy, or null to create one
     * @param copyName the name of the copy, or null to change {@code existing}. The copy keeps its
     *                 secrets unless others are typed.
     * @param generate makes a new key pair, see {@link #newKey}; null to leave the button out
     */
    CredentialEditor(Credential existing, String copyName, String defaultUser,
                     Function<String, Optional<Path>> keyChooser, Consumer<CredentialEditor> generate) {
        this.existing = existing;
        this.copy = copyName != null;
        getStyleClass().add("form");
        var grow = new ColumnConstraints();
        grow.setHgrow(Priority.ALWAYS);
        getColumnConstraints().addAll(new ColumnConstraints(), grow);

        type.getItems().setAll(passwordType, keyType);
        type.setValue(passwordType);
        user.setText(defaultUser);
        switch (existing) {
            case null -> { }
            case PasswordCredential saved -> {
                fill(saved);
                password.setPromptText(tr("credentialEditor.keepSaved"));
            }
            case KeyCredential saved -> {
                fill(saved);
                type.setValue(keyType);
                keyFile.setText(saved.keyFile());
                withoutPassphrase.setSelected(saved.passphrase().isEmpty());
                if (!saved.passphrase().isEmpty()) {
                    passphrase.setPromptText(tr("credentialEditor.keepSaved"));
                }
            }
        }
        if (copy) {
            name.setText(copyName);
        }
        passphrase.disableProperty().bind(withoutPassphrase.selectedProperty());

        var browse = new Button(tr("common.browse"));
        browse.setMinWidth(USE_PREF_SIZE);
        browse.setOnAction(_ -> keyChooser.apply(keyFile.getText())
                .ifPresent(path -> keyFile.setText(path.toString())));
        HBox.setHgrow(keyFile, Priority.ALWAYS);
        var keyRow = new HBox(8, keyFile, browse);
        if (generate != null) {
            var make = new Button(tr("credentialEditor.generate"));
            make.setId("generate-key");
            make.setMinWidth(USE_PREF_SIZE);
            make.setTooltip(new Tooltip(tr("credentialEditor.generateHelp")));
            make.setOnAction(_ -> generate.accept(this));
            keyRow.getChildren().add(make);
        }

        // Fixed rows: getRowCount() ignores hidden ones. Only one type is visible, so they share row 3.
        row(0, tr("common.name"), name);
        row(1, tr("credentialEditor.type"), type);
        row(2, tr("common.user"), user);
        var isKey = type.valueProperty().isEqualTo(keyType);
        show(row(3, tr("common.password"), password), isKey.not());
        show(row(3, tr("credentialEditor.privateKey"), tr("credentialEditor.privateKeyHelp"),
                keyRow), isKey);
        show(row(4, tr("credentialEditor.passphrase"), tr("credentialEditor.passphraseHelp"),
                passphrase), isKey);
        show(row(5, "", withoutPassphrase), isKey);

        name.setId("credential-name");
        type.setId("credential-type");
        user.setId("credential-user");
        password.setId("credential-password");
        keyFile.setId("credential-key");
        passphrase.setId("credential-passphrase");
        withoutPassphrase.setId("credential-no-passphrase");
    }

    /** Creates the credential, or throws an exception whose message explains what is wrong. */
    Credential toCredential() {
        var id = existing == null || copy ? UUID.randomUUID() : existing.id();
        if (type.getValue().equals(passwordType)) {
            var saved = existing instanceof PasswordCredential old ? old.password() : new Secret("");
            return new PasswordCredential(id, name.getText(), user.getText(), typedOr(password, saved));
        }
        var saved = existing instanceof KeyCredential old ? old.passphrase() : new Secret("");
        var chosen = withoutPassphrase.isSelected() ? new Secret("") : typedOr(passphrase, saved);
        if (chosen.isEmpty() && !withoutPassphrase.isSelected()) {
            throw new IllegalArgumentException(tr("credentialEditor.passphraseMissing"));
        }
        return new KeyCredential(id, name.getText(), user.getText(), keyFile.getText(), chosen);
    }

    /**
     * What a new key pair needs, from the form. An empty file becomes {@code suggested}, which is
     * then shown. A new key wants its passphrase typed, or the box that says it has none.
     */
    NewKey newKey(String suggested) {
        if (keyFile.getText().isBlank()) {
            keyFile.setText(suggested);
        }
        var file = SshKeys.file(keyFile.getText());
        if (withoutPassphrase.isSelected()) {
            return new NewKey(file, new Secret(""));
        }
        if (passphrase.getText().isEmpty()) {
            throw new IllegalArgumentException(tr("credentialEditor.newKeyPassphrase"));
        }
        return new NewKey(file, new Secret(passphrase.getText()));
    }

    void focusFirst() {
        name.requestFocus();
    }

    void clear() {
        password.clear();
        passphrase.clear();
    }

    private void fill(Credential saved) {
        name.setText(saved.name());
        user.setText(saved.user());
    }

    private static Secret typedOr(PasswordField field, Secret saved) {
        return field.getText().isEmpty() ? saved : new Secret(field.getText());
    }

    /** Like {@link #row(int, String, Node)}, with a question mark that explains the field. */
    private Node[] row(int index, String text, String help, Node field) {
        return row(index, Forms.beside(Forms.label(text, field), help), field);
    }

    private Node[] row(int index, String text, Node field) {
        return row(index, Forms.label(text, field), field);
    }

    private Node[] row(int index, Region label, Node field) {
        // Unlike addRow(), keeps the columns when two rows share an index.
        add(label, 0, index);
        add(field, 1, index);
        return new Node[]{label, field};
    }

    private static void show(Node[] row, ObservableBooleanValue visible) {
        for (var node : row) {
            node.visibleProperty().bind(visible);
            node.managedProperty().bind(visible);
        }
    }
}
