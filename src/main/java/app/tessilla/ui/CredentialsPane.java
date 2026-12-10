package app.tessilla.ui;

import app.tessilla.profile.HostProfile;
import app.tessilla.profile.ProfileStore;
import app.tessilla.vault.Credential;
import app.tessilla.vault.Credential.KeyCredential;
import app.tessilla.vault.QuickUnlock;
import app.tessilla.vault.Secret;
import app.tessilla.vault.Vault;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.util.StringConverter;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static app.tessilla.i18n.Texts.tr;
import static app.tessilla.ui.Forms.button;
import static app.tessilla.ui.Forms.buttons;
import static app.tessilla.ui.Forms.spacer;
import static app.tessilla.ui.Forms.title;

/** Creates, unlocks and edits the vault. Locking it closes any form and forgets what was typed. */
public final class CredentialsPane extends BorderPane implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(CredentialsPane.class);

    /** Finds the hosts that use a credential. */
    @FunctionalInterface
    public interface HostLookup {
        List<HostProfile> usersOf(UUID credential) throws IOException;
    }

    /** Makes key pairs, and adds them to the keys that the saved hosts accept. */
    public interface KeyTools {

        /** Where a new key goes when the form does not say: a free name in the usual folder. */
        String suggestedFile();

        /** Makes a key pair, and replaces nothing. It can take a second: call it on a background thread. */
        void generate(Path file, Secret passphrase) throws IOException;

        List<HostProfile> hosts() throws IOException;

        /**
         * Connects to a saved host as it is now, which may ask the user, and adds the public key of the
         * credential for the user it logs in as. Call it on a background thread.
         *
         * @return false if the host had the key already
         */
        boolean install(UUID host, KeyCredential key) throws IOException;

        /** Makes the host log in with the credential from now on. */
        void use(UUID host, UUID credential) throws IOException;
    }

    private interface Action {
        void run() throws IOException;
    }

    private final Vault vault;
    private final HostLookup hosts;
    private final String defaultUser;
    private final Function<String, Optional<Path>> keyChooser;
    private final Predicate<String> confirmation;
    /** Null to leave out the keys. */
    private final KeyTools keys;
    private final Vault.Subscription subscription;
    /** Null without the fingerprint. */
    private final QuickUnlock quick;
    private final CheckBox quickChoice = new CheckBox(tr("credentialsPane.quickUnlock"));
    /** Whether the last check found a reader with a finger of the user. */
    private final BooleanProperty readerFound = new SimpleBooleanProperty();

    private final ListView<Credential> list = new ListView<>();
    private final Label error = new Label();
    /** What an action that ended well did. */
    private final Label notice = new Label();
    private final Node listPage;

    private Vault.State shown;
    /** Forgets what was typed in the current page. */
    private Runnable clearPage = () -> { };

    public CredentialsPane(Vault vault, HostLookup hosts, String defaultUser,
                           Function<String, Optional<Path>> keyChooser,
                           Predicate<String> confirmation) {
        this(vault, null, hosts, defaultUser, keyChooser, confirmation);
    }

    /** @param quick unlocks the vault with a finger; null to leave it out */
    public CredentialsPane(Vault vault, QuickUnlock quick, HostLookup hosts, String defaultUser,
                           Function<String, Optional<Path>> keyChooser,
                           Predicate<String> confirmation) {
        this(vault, quick, hosts, defaultUser, keyChooser, confirmation, null);
    }

    /** @param keys makes keys and installs them on the hosts; null to leave that out */
    public CredentialsPane(Vault vault, QuickUnlock quick, HostLookup hosts, String defaultUser,
                           Function<String, Optional<Path>> keyChooser,
                           Predicate<String> confirmation, KeyTools keys) {
        this.vault = vault;
        this.keys = keys;
        this.quick = quick;
        this.hosts = hosts;
        this.defaultUser = defaultUser;
        this.keyChooser = keyChooser;
        this.confirmation = confirmation;

        list.setId("credential-list");
        list.setCellFactory(_ -> {
            var cell = new Cell();
            // As the Edit button.
            cell.setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2 && !cell.isEmpty()) {
                    showEditor(cell.getItem());
                }
            });
            return cell;
        });
        list.setPlaceholder(new Label(tr("credentialsPane.empty")));
        listPage = createListPage();

        error.setId("credential-error");
        Messages.message(error, Messages.Kind.ERROR);
        notice.setId("credential-notice");
        Messages.message(notice, Messages.Kind.SUCCESS);
        getStyleClass().add("hosts-pane");
        getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
        setBottom(new VBox(4, notice, error));
        subscription = vault.onChange(() -> Platform.runLater(this::refresh));
        refresh();
        offerQuickUnlock();
    }

    /** Shows the choice only if there is a reader with a finger, or if it is already on. */
    private void offerQuickUnlock() {
        quickChoice.setId("quick-unlock");
        quickChoice.setTooltip(new Tooltip(tr("credentialsPane.quickUnlockHelp")));
        quickChoice.setWrapText(true);
        quickChoice.setVisible(false);
        quickChoice.setManaged(false);
        if (quick == null) {
            return;
        }
        quickChoice.setSelected(quick.isEnabled());
        quickChoice.selectedProperty().subscribe(quick::setEnabled);
        quickChoice.visibleProperty().bind(readerFound.or(quickChoice.selectedProperty()));
        quickChoice.managedProperty().bind(quickChoice.visibleProperty());
        checkReader();
    }

    /** The reader may be connected or unplugged at any time. */
    private void checkReader() {
        Thread.ofVirtual().name("fingerprint-check").start(() -> {
            boolean found = quick.readerReady();
            Platform.runLater(() -> readerFound.set(found));
        });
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
        notice.setText("");
        setCenter(page);
    }

    private void showCreation() {
        var password = passwordField("new-password");
        var repeated = passwordField("repeat-password");
        var create = button(tr("credentialsPane.create"), "create-vault", () -> {
            if (check(password, repeated)) {
                var text = password.getText();
                runSlowly(() -> vault.create(text));
            }
        });
        create.setDefaultButton(true);
        showPage(page(title(tr("credentialsPane.create")),
                wrap(new Label(tr("credentialsPane.createHelp"))),
                new Label(tr("credentialsPane.newMaster", Vault.MIN_PASSWORD_LENGTH)), password,
                new Label(tr("credentialsPane.repeat")), repeated, buttons(create)), () -> {
            password.clear();
            repeated.clear();
        });
        password.requestFocus();
    }

    private void showUnlock() {
        var password = passwordField("master-password");
        var unlock = button(tr("credentialsPane.unlock"), "unlock-vault", () -> {
            var text = password.getText();
            password.clear();
            runSlowly(() -> vault.unlock(text));
        });
        unlock.setDefaultButton(true);
        if (quick == null || !quick.isAvailable()) {
            showPage(page(title(tr("credentialsPane.locked")), new Label(tr("credentialsPane.master")), password,
                    buttons(unlock)), password::clear);
            password.requestFocus();
            return;
        }
        // The reader waits only when asked, so that it stays free for other programs.
        var status = wrap(new Label());
        status.setId("finger-status");
        var waiting = new Vault.Subscription[1];
        var finger = button(tr("credentialsPane.useFinger"), "unlock-finger", () -> { });
        finger.setGraphic(Icons.icon(FontAwesomeSolid.FINGERPRINT));
        finger.visibleProperty().bind(readerFound);
        finger.managedProperty().bind(readerFound);
        checkReader();
        finger.setOnAction(_ -> {
            finger.setDisable(true);
            error.setText("");
            waiting[0] = quick.waitForFinger(next -> Platform.runLater(() -> {
                status.setText(next.message());
                if (next.kind() == QuickUnlock.Kind.STOPPED) {
                    finger.setDisable(!quick.isAvailable());
                    if (waiting[0] != null) {
                        waiting[0].close();
                    }
                }
            }));
        });
        showPage(page(title(tr("credentialsPane.locked")), new Label(tr("credentialsPane.master")), password,
                buttons(finger, unlock), status), () -> {
            password.clear();
            if (waiting[0] != null) {
                waiting[0].close();
            }
        });
        password.requestFocus();
    }

    private Node createListPage() {
        VBox.setVgrow(list, Priority.ALWAYS);
        var edit = button(tr("common.edit"), "edit-credential", () -> showEditor(selected()));
        var duplicate = button(tr("credentialsPane.duplicate"), "duplicate-credential",
                () -> showEditor(selected(), true));
        duplicate.setTooltip(new Tooltip(tr("credentialsPane.duplicateHelp")));
        var delete = button(tr("common.delete"), "delete-credential", () -> delete(selected()));
        var none = list.getSelectionModel().selectedItemProperty().isNull();
        edit.disableProperty().bind(none);
        duplicate.disableProperty().bind(none);
        delete.disableProperty().bind(none);
        var actions = new HBox(8, button(tr("credentialsPane.new"), "new-credential", () -> showEditor(null)),
                edit, duplicate, delete);
        if (keys != null) {
            var install = button(tr("credentialsPane.install"), "install-key", () -> {
                if (selected() instanceof KeyCredential key) {
                    showInstall(key);
                }
            });
            install.setTooltip(new Tooltip(tr("credentialsPane.installHelp")));
            install.disableProperty().bind(list.getSelectionModel().selectedItemProperty()
                    .map(item -> !(item instanceof KeyCredential)).orElse(true));
            actions.getChildren().add(install);
        }
        return page(title(tr("credentialsPane.title")), list, quickChoice,
                new HBox(8, actions, spacer(),
                        button(tr("credentialsPane.changePasswordMenu"), "change-password", this::showPasswordChange),
                        button(tr("credentialsPane.lock"), "lock-vault", vault::lock)));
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
        showEditor(credential, false);
    }

    /** @param copy whether to save a copy of {@code credential}, which is saved only if confirmed */
    private void showEditor(Credential credential, boolean copy) {
        // Leaving the list empties it, so remember what to select when coming back.
        var previous = selectedId();
        var copyName = copy ? ProfileStore.copyName(credential.name(),
                vault.credentials().orElse(List.of()).stream().map(Credential::name).toList()) : null;
        var editor = new CredentialEditor(credential, copyName, defaultUser, keyChooser,
                keys == null ? null : this::generate);
        var save = button(tr("common.save"), "save-credential", () -> attempt(() -> {
            var changed = editor.toCredential();
            vault.save(changed);
            showList(changed.id());
        }));
        save.setDefaultButton(true);
        showPage(page(title(credential == null ? tr("credentialsPane.newCredential")
                        : copy ? tr("credentialsPane.duplicateCredential") : tr("credentialsPane.editCredential")), editor,
                wrap(new Label(tr("credentialsPane.keyHelp"))),
                buttons(cancelButton(previous), save)), editor::clear);
        editor.focusFirst();
    }

    /** Makes the key pair that the form describes, and tells where it is. */
    private void generate(CredentialEditor editor) {
        CredentialEditor.NewKey wanted;
        try {
            error.setText("");
            notice.setText("");
            wanted = editor.newKey(keys.suggestedFile());
        } catch (IllegalArgumentException e) {
            showError(e);
            return;
        }
        runSlowly(() -> keys.generate(wanted.file(), wanted.passphrase()),
                () -> notice.setText(tr("credentialsPane.generated", wanted.file() + ".pub")));
    }

    /** Adds the public key of the credential to the keys that a host accepts. */
    private void showInstall(KeyCredential key) {
        List<HostProfile> all;
        try {
            all = keys.hosts().stream()
                    .sorted(Comparator.comparing(HostProfile::name, String.CASE_INSENSITIVE_ORDER)).toList();
        } catch (IOException e) {
            showError(e);
            return;
        }
        var host = new ComboBox<HostProfile>();
        host.setId("install-host");
        host.getItems().setAll(all);
        host.setMaxWidth(Double.MAX_VALUE);
        host.setConverter(new StringConverter<>() {
            @Override
            public String toString(HostProfile profile) {
                return profile == null ? "" : profile.name() + "   " + loginOf(profile) + "@" + profile.host();
            }

            @Override
            public HostProfile fromString(String text) {
                return null;
            }
        });
        var use = new CheckBox(tr("credentialsPane.useOnHost"));
        use.setId("install-use");
        use.setSelected(true);
        use.setWrapText(true);
        var install = button(tr("credentialsPane.installButton"), "confirm-install", () -> {
            var chosen = host.getValue();
            boolean useIt = use.isSelected();
            var login = loginOf(chosen);
            if (useIt && !login.equals(key.user())) {
                showError(new IllegalArgumentException(
                        tr("credentialsPane.otherUser", key.user(), chosen.name(), login)));
                return;
            }
            var added = new boolean[1];
            runSlowly(() -> added[0] = keys.install(chosen.id(), key), () -> attempt(() -> {
                if (useIt) {
                    keys.use(chosen.id(), key.id());
                }
                showList(key.id());
                notice.setText(tr(added[0] ? "credentialsPane.installed" : "credentialsPane.alreadyInstalled",
                        key.keyFile(), login + "@" + chosen.name())
                        + (useIt ? " " + tr("credentialsPane.nowUsed", chosen.name()) : ""));
            }));
        });
        install.setDefaultButton(true);
        install.disableProperty().bind(host.valueProperty().isNull());
        showPage(page(title(tr("credentialsPane.installTitle", key.name())),
                wrap(new Label(tr("credentialsPane.installExplained", key.keyFile()))),
                new Label(tr("credentialsPane.installHost")), host, use,
                buttons(cancelButton(key.id()), install)), () -> { });
        host.requestFocus();
    }

    /** The user that a saved host logs in as. */
    private String loginOf(HostProfile profile) {
        if (profile.credential() == null) {
            return profile.user();
        }
        return vault.credentials().orElse(List.of()).stream()
                .filter(saved -> saved.id().equals(profile.credential())).map(Credential::user)
                .findFirst().orElse(profile.user());
    }

    private void showPasswordChange() {
        var previous = selectedId();
        var current = passwordField("current-password");
        var password = passwordField("new-password");
        var repeated = passwordField("repeat-password");
        var change = button(tr("credentialsPane.changePassword"), "confirm-password", () -> {
            if (check(password, repeated)) {
                var old = current.getText();
                var text = password.getText();
                runSlowly(() -> vault.changePassword(old, text), () -> showList(previous));
            }
        });
        change.setDefaultButton(true);
        showPage(page(title(tr("credentialsPane.changeTitle")),
                new Label(tr("credentialsPane.currentPassword")), current,
                new Label(tr("credentialsPane.newPassword", Vault.MIN_PASSWORD_LENGTH)), password,
                new Label(tr("credentialsPane.repeatNew")), repeated,
                wrap(new Label(tr("credentialsPane.oldCopies"))),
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
                throw new IllegalArgumentException(tr("credentialsPane.used", users));
            }
            if (confirmation.test(tr("credentialsPane.confirmDelete", credential.name()))) {
                vault.delete(credential.id());
            }
        });
    }

    private boolean check(PasswordField password, PasswordField repeated) {
        boolean equal = password.getText().equals(repeated.getText());
        error.setText(equal ? "" : tr("credentialsPane.different"));
        return equal;
    }

    private void attempt(Action action) {
        error.setText("");
        notice.setText("");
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
                problem = new IOException(tr("credentialsPane.noMemory"));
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
        var cancel = button(tr("common.cancel"), "cancel-credential", () -> showList(toSelect));
        cancel.setCancelButton(true);
        return cancel;
    }

    private static PasswordField passwordField(String id) {
        var field = new PasswordField();
        field.setId(id);
        return field;
    }

    private static Label wrap(Label label) {
        label.setWrapText(true);
        label.setMinHeight(USE_PREF_SIZE);
        return label;
    }

    private static VBox page(Node... nodes) {
        return new VBox(10, nodes);
    }

    private static final class Cell extends ListCell<Credential> {

        @Override
        protected void updateItem(Credential credential, boolean empty) {
            super.updateItem(credential, empty);
            setText(empty || credential == null ? null : credential.name() + "   " + credential.user() + "   "
                    + switch (credential) {
                        case Credential.PasswordCredential _ -> tr("credentialsPane.withPassword");
                        case Credential.KeyCredential key -> key.keyFile();
                    });
        }
    }
}
