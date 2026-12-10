package app.tessilla.ui;

import app.tessilla.sync.CloudSync;
import app.tessilla.sync.CloudSync.State;
import app.tessilla.sync.SyncSettings;
import app.tessilla.vault.Credential;
import app.tessilla.vault.Credential.PasswordCredential;
import app.tessilla.vault.Vault;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;

import static app.tessilla.i18n.Texts.tr;
import static app.tessilla.ui.Forms.button;
import static app.tessilla.ui.Forms.row;
import static app.tessilla.ui.Forms.wrapped;

/** Sets up the synchronization of the preferences. The rules are in {@link CloudSync}. */
public final class CloudPane extends BorderPane implements AutoCloseable {

    /** @param id credential to use, or null for none */
    private record Choice(UUID id, String label) {
    }

    private static final Logger LOG = LoggerFactory.getLogger(CloudPane.class);

    private final CloudSync sync;
    private final Vault vault;
    private final BiPredicate<String, String> confirmation;
    private final BooleanSupplier unlock;
    private final Vault.Subscription subscription;

    private final CheckBox enabled = new CheckBox(tr("cloudPane.automatic"));
    private final TextField url = new TextField();
    private final TextField folder = new TextField();
    private final ComboBox<Choice> credential = new ComboBox<>();
    private final TextField interval = new TextField();
    private final Label status = wrapped("");
    private final Label error = wrapped("");
    private final Messages.Attempt attempt =
            Messages.attempts(error, LOG, "Could not save the synchronization settings", "cloudPane.notSaved");
    private final Button now = button(tr("cloudPane.now"), "sync-now", this::syncNow);
    private final Button keepLocal = button(tr("cloudPane.keepLocal"), "sync-keep-local", this::keepLocal);
    private final Button useRemote = button(tr("cloudPane.useRemote"), "sync-use-remote", this::useRemote);
    private final Button remove = button(tr("cloudPane.remove"), "sync-remove", this::remove);
    private final Button unlockButton = button(tr("cloudPane.unlock"), "sync-unlock", this::unlockAndSync);

    /**
     * @param onCredentials shows the credentials
     * @param confirmation  asks the user a question, given the name of the action, and returns whether to go on
     * @param unlock        asks for the master password, and returns whether the vault is unlocked
     */
    public CloudPane(CloudSync sync, Vault vault, Runnable onCredentials, BiPredicate<String, String> confirmation,
                     BooleanSupplier unlock) {
        this.sync = sync;
        this.vault = vault;
        this.confirmation = confirmation;
        this.unlock = unlock;

        enabled.setId("sync-enabled");
        url.setId("sync-url");
        url.setPromptText(tr("cloudPane.exampleUrl"));
        folder.setId("sync-folder");
        interval.setId("sync-interval");
        credential.setId("sync-credential");
        credential.setMaxWidth(Double.MAX_VALUE);
        credential.setConverter(new StringConverter<>() {
            @Override
            public String toString(Choice choice) {
                return choice == null ? "" : choice.label();
            }

            @Override
            public Choice fromString(String text) {
                throw new UnsupportedOperationException("The list is not editable");
            }
        });
        // The credentials may have changed in the other tab.
        credential.setOnShowing(_ -> updateCredentials(selectedCredential()));
        HBox.setHgrow(credential, Priority.ALWAYS);
        var manage = button(tr("cloudPane.manage"), "sync-credentials", onCredentials);

        var form = new GridPane();
        form.getStyleClass().add("form");
        var fields = new ColumnConstraints();
        fields.setHgrow(Priority.ALWAYS);
        form.getColumnConstraints().addAll(new ColumnConstraints(), fields);
        row(form, tr("cloudPane.service"), new Label("WebDAV"));
        row(form, tr("cloudPane.address"), url);
        row(form, tr("cloudPane.folder"), folder);
        row(form, tr("cloudPane.credential"), new HBox(8, credential, manage));
        row(form, tr("cloudPane.interval"), interval);
        row(form, "", enabled);

        status.setId("sync-status");
        error.setId("sync-error");
        Messages.message(error, Messages.Kind.ERROR);
        Messages.message(status, Messages.Kind.INFO);
        var save = button(tr("common.save"), "sync-save", this::save);
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var buttons = new HBox(8, remove, spacer, now, save);
        buttons.setAlignment(Pos.CENTER_LEFT);
        for (var button : List.of(keepLocal, useRemote, unlockButton)) {
            button.managedProperty().bind(button.visibleProperty());
        }
        var title = new Label(tr("cloudPane.title"));
        title.getStyleClass().add("page-title");
        var content = new VBox(12, title,
                wrapped(tr("cloudPane.help")),
                form, buttons, status, new HBox(8, unlockButton, keepLocal, useRemote));
        content.getStyleClass().add("settings-content");
        var scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        getStyleClass().add("hosts-pane");
        getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
        setCenter(scroll);
        setBottom(error);

        subscription = vault.onChange(() -> Platform.runLater(() -> {
            updateCredentials(selectedCredential());
            showStatus();
        }));
        sync.setOnChange(this::showStatus);
        showConfig();
        showStatus();
    }

    /** Stops following the vault and the synchronization, which goes on. */
    @Override
    public void close() {
        subscription.close();
        sync.setOnChange(() -> { });
    }

    /** Shows the saved settings again, after they changed elsewhere: what was typed is lost. */
    public void reload() {
        error.setText("");
        showConfig();
        showStatus();
    }

    private void showConfig() {
        var config = sync.config();
        enabled.setSelected(config.map(SyncSettings::enabled).orElse(false));
        url.setText(config.map(SyncSettings::url).orElse(""));
        folder.setText(config.map(SyncSettings::folder).orElse("/Applications/Tessilla"));
        interval.setText(Integer.toString(
                config.map(SyncSettings::intervalSeconds).orElse(SyncSettings.DEFAULT_INTERVAL)));
        updateCredentials(config.map(SyncSettings::credential).orElse(null));
    }

    private void showStatus() {
        var current = sync.status();
        Messages.show(status, switch (current.state()) {
            case DONE -> Messages.Kind.SUCCESS;
            case CONFLICT, LOCKED -> Messages.Kind.WARNING;
            case FAILED -> Messages.Kind.ERROR;
            case IDLE, RUNNING -> Messages.Kind.INFO;
        }, current.message());
        boolean configured = sync.config().isPresent();
        boolean running = current.state() == State.RUNNING;
        boolean conflict = current.state() == State.CONFLICT;
        now.setDisable(!configured || running);
        remove.setDisable(!configured);
        keepLocal.setVisible(conflict);
        useRemote.setVisible(conflict && current.canUseRemote());
        // The password of the server is in the vault.
        unlockButton.setVisible(configured && vault.state() == Vault.State.LOCKED);
    }

    private void save() {
        attempt.run(() -> {
            int seconds;
            try {
                seconds = Integer.parseInt(interval.getText().strip());
            } catch (NumberFormatException _) {
                throw new IllegalArgumentException(tr("cloudPane.notInteger"));
            }
            sync.configure(new SyncSettings(enabled.isSelected(), url.getText(), folder.getText(),
                    selectedCredential(), seconds));
            showStatus();
        });
    }

    /** Uses what is saved, which can be different from what is in the form. */
    private void syncNow() {
        error.setText("");
        // Without the password it would only say to unlock the vault.
        if (vault.state() == Vault.State.LOCKED && !unlock.getAsBoolean()) {
            return;
        }
        sync.syncNow();
    }

    private void unlockAndSync() {
        error.setText("");
        if (unlock.getAsBoolean()) {
            sync.syncNow();
        }
    }

    private void keepLocal() {
        if (confirmation.test(tr("cloudPane.confirmLocal"), tr("cloudPane.replace"))) {
            sync.keepLocal();
        }
    }

    private void useRemote() {
        if (confirmation.test(tr("cloudPane.confirmRemote", sync.backupFile()), tr("cloudPane.replace"))) {
            sync.useRemote();
        }
    }

    private void remove() {
        if (confirmation.test(tr("cloudPane.confirmRemove"), tr("cloudPane.remove"))) {
            attempt.run(() -> {
                sync.remove();
                showConfig();
                showStatus();
            });
        }
    }

    private UUID selectedCredential() {
        return credential.getValue() == null ? null : credential.getValue().id();
    }

    /** Shows the credentials with a password. Keeps the current choice, even when its name is not known. */
    private void updateCredentials(UUID selected) {
        var available = vault.credentials();
        var choices = new ArrayList<Choice>();
        for (Credential item : available.orElse(List.of())) {
            if (item instanceof PasswordCredential) {
                choices.add(new Choice(item.id(), item.name() + " (" + item.user() + ")"));
            }
        }
        var current = choices.stream().filter(choice -> choice.id().equals(selected)).findFirst();
        if (current.isEmpty() && selected != null) {
            choices.add(new Choice(selected, available.isPresent()
                    ? tr("cloudPane.unavailable") : tr("cloudPane.lockedCredential")));
        }
        credential.setPromptText(switch (vault.state()) {
            case LOCKED -> tr("cloudPane.vaultLocked");
            case MISSING -> tr("cloudPane.vaultMissing");
            case UNLOCKED -> choices.isEmpty() ? tr("cloudPane.noCredentials") : tr("cloudPane.choose");
        });
        if (!credential.getItems().equals(choices)) {
            credential.getItems().setAll(choices);
        }
        credential.setValue(choices.stream().filter(choice -> choice.id().equals(selected)).findFirst().orElse(null));
    }
}
