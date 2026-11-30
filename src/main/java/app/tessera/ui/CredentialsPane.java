package app.tessera.ui;

import app.tessera.profile.HostProfile;
import app.tessera.vault.Credential;
import app.tessera.vault.Vault;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Creates, unlocks and edits the vault. Locking it closes any form and forgets what was typed. */
public final class CredentialsPane extends BorderPane implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(CredentialsPane.class);

    /** Finds the hosts that use a credential. */
    @FunctionalInterface
    public interface HostLookup {
        List<HostProfile> usersOf(UUID credential) throws IOException;
    }

    private interface Action {
        void run() throws IOException;
    }

    private final Vault vault;
    private final HostLookup hosts;
    private final String defaultUser;
    private final Function<String, Optional<Path>> keyChooser;
    private final Predicate<String> confirmation;
    private final Vault.Subscription subscription;

    private final ListView<Credential> list = new ListView<>();
    private final Label error = new Label();
    private final Node listPage;

    private Vault.State shown;
    /** Forgets what was typed in the current page. */
    private Runnable clearPage = () -> { };

    public CredentialsPane(Vault vault, HostLookup hosts, String defaultUser,
                           Function<String, Optional<Path>> keyChooser,
                           Predicate<String> confirmation) {
        this.vault = vault;
        this.hosts = hosts;
        this.defaultUser = defaultUser;
        this.keyChooser = keyChooser;
        this.confirmation = confirmation;

        list.setId("credential-list");
        list.setCellFactory(_ -> new Cell());
        list.setPlaceholder(new Label("Nessuna credenziale"));
        listPage = createListPage();

        error.setId("credential-error");
        error.getStyleClass().add("form-error");
        wrap(error);
        error.managedProperty().bind(error.textProperty().isNotEmpty());
        getStyleClass().add("hosts-pane");
        getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
        setBottom(error);
        subscription = vault.onChange(() -> Platform.runLater(this::refresh));
        refresh();
    }

    /** Stops following the vault and forgets what was typed. */
    @Override
    public void close() {
        subscription.close();
        clearPage.run();
    }

    private void refresh() {
        var state = vault.state();
        if (state != shown) {
            shown = state;
            switch (state) {
                case MISSING -> showCreation();
                case LOCKED -> showUnlock();
                case UNLOCKED -> showList();
            }
        } else if (getCenter() == listPage) {
            updateList(selectedId());
        }
    }

    private void showPage(Node page, Runnable clear) {
        clearPage.run();
        clearPage = clear;
        error.setText("");
        setCenter(page);
    }

    private void showCreation() {
        var password = passwordField("new-password");
        var repeated = passwordField("repeat-password");
        var create = button("Crea il vault", "create-vault", () -> {
            if (check(password, repeated)) {
                var text = password.getText();
                runSlowly(() -> vault.create(text));
            }
        });
        create.setDefaultButton(true);
        showPage(page(title("Crea il vault"),
                wrap(new Label("Il vault contiene le credenziali, cifrate con una password principale. "
                        + "Se la dimentichi, non c'è modo di recuperarle.")),
                new Label("Password principale (almeno " + Vault.MIN_PASSWORD_LENGTH + " caratteri)"), password,
                new Label("Ripeti la password"), repeated, buttons(create)), () -> {
            password.clear();
            repeated.clear();
        });
        password.requestFocus();
    }

    private void showUnlock() {
        var password = passwordField("master-password");
        var unlock = button("Sblocca", "unlock-vault", () -> {
            var text = password.getText();
            password.clear();
            runSlowly(() -> vault.unlock(text));
        });
        unlock.setDefaultButton(true);
        showPage(page(title("Vault bloccato"), new Label("Password principale"), password, buttons(unlock)),
                password::clear);
        password.requestFocus();
    }

    private Node createListPage() {
        VBox.setVgrow(list, Priority.ALWAYS);
        var edit = button("Modifica", "edit-credential", () -> showEditor(selected()));
        var delete = button("Elimina", "delete-credential", () -> delete(selected()));
        var none = list.getSelectionModel().selectedItemProperty().isNull();
        edit.disableProperty().bind(none);
        delete.disableProperty().bind(none);
        return page(title("Credenziali"), list,
                new HBox(8, button("Nuova", "new-credential", () -> showEditor(null)), edit, delete, spacer(),
                        button("Cambia password…", "change-password", this::showPasswordChange),
                        button("Blocca", "lock-vault", vault::lock)));
    }

    private void showList() {
        showList(null);
    }

    private void showList(UUID toSelect) {
        showPage(listPage, () -> list.getItems().clear());
        updateList(toSelect);
    }

    private void updateList(UUID toSelect) {
        var selected = Optional.ofNullable(toSelect);
        list.getItems().setAll(vault.credentials().orElse(List.of()));
        list.getSelectionModel().clearSelection();
        selected.flatMap(id -> list.getItems().stream().filter(item -> item.id().equals(id)).findFirst())
                .ifPresent(list.getSelectionModel()::select);
    }

    private Credential selected() {
        return list.getSelectionModel().getSelectedItem();
    }

    private UUID selectedId() {
        return selected() == null ? null : selected().id();
    }

    private void showEditor(Credential credential) {
        // Leaving the list empties it, so remember what to select when coming back.
        var previous = selectedId();
        var editor = new CredentialEditor(credential, defaultUser, keyChooser);
        var save = button("Salva", "save-credential", () -> attempt(() -> {
            var changed = editor.toCredential();
            vault.save(changed);
            showList(changed.id());
        }));
        save.setDefaultButton(true);
        showPage(page(title(credential == null ? "Nuova credenziale" : "Modifica credenziale"), editor,
                wrap(new Label("Di una chiave si salvano solo il percorso e la passphrase: "
                        + "il file resta dov'è.")),
                buttons(cancelButton(previous), save)), editor::clear);
        editor.focusFirst();
    }

    private void showPasswordChange() {
        var previous = selectedId();
        var current = passwordField("current-password");
        var password = passwordField("new-password");
        var repeated = passwordField("repeat-password");
        var change = button("Cambia password", "confirm-password", () -> {
            if (check(password, repeated)) {
                var old = current.getText();
                var text = password.getText();
                runSlowly(() -> vault.changePassword(old, text), () -> showList(previous));
            }
        });
        change.setDefaultButton(true);
        showPage(page(title("Cambia la password principale"),
                new Label("Password attuale"), current,
                new Label("Nuova password (almeno " + Vault.MIN_PASSWORD_LENGTH + " caratteri)"), password,
                new Label("Ripeti la nuova password"), repeated,
                wrap(new Label("Le vecchie copie del vault, per esempio nei backup, si aprono ancora con la "
                        + "vecchia password. Se qualcuno la conosce, cambia anche le password salvate.")),
                buttons(cancelButton(previous), change)), () -> {
            current.clear();
            password.clear();
            repeated.clear();
        });
        current.requestFocus();
    }

    private void delete(Credential credential) {
        attempt(() -> {
            var users = hosts.usersOf(credential.id()).stream().map(HostProfile::name)
                    .collect(Collectors.joining(", "));
            if (!users.isEmpty()) {
                throw new IllegalArgumentException(
                        "È usata da questi host: " + users + ". Prima scegli per loro un'altra credenziale");
            }
            if (confirmation.test("Eliminare la credenziale \"" + credential.name() + "\"? Non si può annullare.")) {
                vault.delete(credential.id());
            }
        });
    }

    private boolean check(PasswordField password, PasswordField repeated) {
        boolean equal = password.getText().equals(repeated.getText());
        error.setText(equal ? "" : "Le due password sono diverse");
        return equal;
    }

    private void attempt(Action action) {
        error.setText("");
        try {
            action.run();
        } catch (IllegalArgumentException | IOException e) {
            showError(e);
        }
    }

    private void runSlowly(Action action) {
        runSlowly(action, () -> { });
    }

    /** Runs an action that derives a key, without freezing the terminals. */
    private void runSlowly(Action action, Runnable onSuccess) {
        error.setText("");
        var page = getCenter();
        page.setDisable(true);
        Thread.ofVirtual().start(() -> {
            Exception problem = null;
            try {
                action.run();
            } catch (IllegalArgumentException | IOException e) {
                problem = e;
            } catch (OutOfMemoryError _) {
                problem = new IOException("Memoria insufficiente per aprire il vault");
            }
            var result = problem;
            Platform.runLater(() -> {
                page.setDisable(false);
                // The page may have changed in the meantime, for example because the vault was locked.
                if (getCenter() != page) {
                    return;
                }
                if (result != null) {
                    showError(result);
                    page.lookupAll(".password-field").stream().findFirst().ifPresent(Node::requestFocus);
                } else {
                    onSuccess.run();
                }
            });
        });
    }

    private void showError(Exception problem) {
        LOG.info("Vault operation refused: {}", problem.getClass().getSimpleName());
        error.setText(problem.getMessage());
    }

    private Button cancelButton(UUID toSelect) {
        var cancel = button("Annulla", "cancel-credential", () -> showList(toSelect));
        cancel.setCancelButton(true);
        return cancel;
    }

    private static PasswordField passwordField(String id) {
        var field = new PasswordField();
        field.setId(id);
        return field;
    }

    private static Button button(String text, String id, Runnable action) {
        var button = new Button(text);
        button.setId(id);
        button.setMinWidth(USE_PREF_SIZE);
        button.setOnAction(_ -> action.run());
        return button;
    }

    private static Label title(String text) {
        var title = new Label(text);
        title.getStyleClass().add("page-title");
        return title;
    }

    private static Label wrap(Label label) {
        label.setWrapText(true);
        label.setMinHeight(USE_PREF_SIZE);
        return label;
    }

    private static VBox page(Node... nodes) {
        return new VBox(10, nodes);
    }

    private static HBox buttons(Node... nodes) {
        var row = new HBox(8, spacer());
        row.getChildren().addAll(nodes);
        return row;
    }

    private static Region spacer() {
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    private static final class Cell extends ListCell<Credential> {

        @Override
        protected void updateItem(Credential credential, boolean empty) {
            super.updateItem(credential, empty);
            setText(empty || credential == null ? null : credential.name() + "   " + credential.user() + "   "
                    + switch (credential) {
                        case Credential.PasswordCredential _ -> "password";
                        case Credential.KeyCredential key -> key.keyFile();
                    });
        }
    }
}
