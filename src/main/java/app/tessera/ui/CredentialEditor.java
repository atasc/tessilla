package app.tessera.ui;

import app.tessera.vault.Credential;
import app.tessera.vault.Credential.KeyCredential;
import app.tessera.vault.Credential.PasswordCredential;
import app.tessera.vault.Secret;
import javafx.beans.value.ObservableBooleanValue;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/** Form for one credential. Saved secrets are never shown: an empty field keeps the saved one. */
final class CredentialEditor extends GridPane {

    private static final String PASSWORD = "Password";
    private static final String KEY = "Chiave privata";

    private final Credential existing;
    private final TextField name = new TextField();
    private final ComboBox<String> type = new ComboBox<>();
    private final TextField user = new TextField();
    private final PasswordField password = new PasswordField();
    private final TextField keyFile = new TextField();
    private final PasswordField passphrase = new PasswordField();
    private final CheckBox withoutPassphrase = new CheckBox("La chiave non ha una passphrase");

    /** @param existing the credential to change, or null to create one */
    CredentialEditor(Credential existing, String defaultUser, Function<String, Optional<Path>> keyChooser) {
        this.existing = existing;
        getStyleClass().add("form");
        var grow = new ColumnConstraints();
        grow.setHgrow(Priority.ALWAYS);
        getColumnConstraints().addAll(new ColumnConstraints(), grow);

        type.getItems().setAll(PASSWORD, KEY);
        type.setValue(PASSWORD);
        user.setText(defaultUser);
        switch (existing) {
            case null -> { }
            case PasswordCredential saved -> {
                fill(saved);
                password.setPromptText("Lascia vuoto per non cambiarla");
            }
            case KeyCredential saved -> {
                fill(saved);
                type.setValue(KEY);
                keyFile.setText(saved.keyFile());
                withoutPassphrase.setSelected(saved.passphrase().isEmpty());
                if (!saved.passphrase().isEmpty()) {
                    passphrase.setPromptText("Lascia vuoto per non cambiarla");
                }
            }
        }
        passphrase.disableProperty().bind(withoutPassphrase.selectedProperty());

        var browse = new Button("Sfoglia…");
        browse.setMinWidth(USE_PREF_SIZE);
        browse.setOnAction(_ -> keyChooser.apply(keyFile.getText())
                .ifPresent(path -> keyFile.setText(path.toString())));
        HBox.setHgrow(keyFile, Priority.ALWAYS);

        // Fixed rows: getRowCount() ignores hidden ones. Only one type is visible, so they share row 3.
        row(0, "Nome", name);
        row(1, "Tipo", type);
        row(2, "Utente", user);
        var isKey = type.valueProperty().isEqualTo(KEY);
        show(row(3, "Password", password), isKey.not());
        show(row(3, "Chiave privata", new HBox(8, keyFile, browse)), isKey);
        show(row(4, "Passphrase", passphrase), isKey);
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
        var id = existing == null ? UUID.randomUUID() : existing.id();
        if (type.getValue().equals(PASSWORD)) {
            var saved = existing instanceof PasswordCredential old ? old.password() : new Secret("");
            return new PasswordCredential(id, name.getText(), user.getText(), typedOr(password, saved));
        }
        var saved = existing instanceof KeyCredential old ? old.passphrase() : new Secret("");
        var chosen = withoutPassphrase.isSelected() ? new Secret("") : typedOr(passphrase, saved);
        if (chosen.isEmpty() && !withoutPassphrase.isSelected()) {
            throw new IllegalArgumentException("Scrivi la passphrase, oppure indica che la chiave non ne ha una");
        }
        return new KeyCredential(id, name.getText(), user.getText(), keyFile.getText(), chosen);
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

    private Node[] row(int index, String text, Node field) {
        var label = new Label(text);
        label.setMinWidth(USE_PREF_SIZE);
        label.setLabelFor(field);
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
