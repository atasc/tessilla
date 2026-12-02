package app.tessera.ui;

import app.tessera.sync.CloudSync;
import app.tessera.sync.CloudSync.State;
import app.tessera.sync.SyncSettings;
import app.tessera.vault.Credential;
import app.tessera.vault.Credential.PasswordCredential;
import app.tessera.vault.Vault;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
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

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;

import static app.tessera.i18n.Texts.tr;

/** Sets up the synchronization of the preferences. The rules are in {@link CloudSync}. */
public final class CloudPane extends BorderPane implements AutoCloseable {

    /** @param id credential to use, or null for none */
    private record Choice(UUID id, String label) {
    }

    private static final Logger LOG = LoggerFactory.getLogger(CloudPane.class);

    private final CloudSync sync;
    private final Vault vault;
    private final BiPredicate<String, String> confirmation;
    private final Vault.Subscription subscription;

    private final CheckBox enabled = new CheckBox(tr("cloudPane.automatic"));
    private final TextField url = new TextField();
    private final TextField folder = new TextField();
    private final ComboBox<Choice> credential = new ComboBox<>();
    private final TextField interval = new TextField();
    private final Label status = wrapped("");
    private final Label error = wrapped("");
    private final Button now = button(tr("cloudPane.now"), "sync-now", this::syncNow);
    private final Button keepLocal = button(tr("cloudPane.keepLocal"), "sync-keep-local", this::keepLocal);
    private final Button useRemote = button(tr("cloudPane.useRemote"), "sync-use-remote", this::useRemote);
    private final Button remove = button(tr("cloudPane.remove"), "sync-remove", this::remove);

    /**
     * @param onCredentials shows the credentials
     * @param confirmation  asks the user a question, given the name of the action, and returns whether to go on
     */
    public CloudPane(CloudSync sync, Vault vault, Runnable onCredentials, BiPredicate<String, String> confirmation) {
        this.sync = sync;
        this.vault = vault;
        this.confirmation = confirmation;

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
        for (var button : List.of(keepLocal, useRemote)) {
            button.managedProperty().bind(button.visibleProperty());
        }
        var title = new Label(tr("cloudPane.title"));
        title.getStyleClass().add("page-title");
        var content = new VBox(12, title,
                wrapped(tr("cloudPane.help")),
                form, buttons, status, new HBox(8, keepLocal, useRemote));
        content.getStyleClass().add("settings-content");
        var scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        getStyleClass().add("hosts-pane");
        getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
        setCenter(scroll);
        setBottom(error);

        subscription = vault.onChange(() -> Platform.runLater(() -> updateCredentials(selectedCredential())));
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

    private void showConfig() {
        var config = sync.config();
        enabled.setSelected(config.map(SyncSettings::enabled).orElse(false));
        url.setText(config.map(SyncSettings::url).orElse(""));
        folder.setText(config.map(SyncSettings::folder).orElse("/Applications/Tessera"));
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
    }

    private void save() {
        attempt(() -> {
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
        sync.syncNow();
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
            attempt(() -> {
                sync.remove();
                showConfig();
                showStatus();
            });
        }
    }

    private interface Action {
        void run() throws IOException;
    }

    private void attempt(Action action) {
        error.setText("");
        try {
            action.run();
        } catch (IllegalArgumentException e) {
            error.setText(e.getMessage());
        } catch (IOException e) {
            LOG.warn("Could not save the synchronization settings", e);
            error.setText(tr("cloudPane.notSaved", e.getMessage()));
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

    private static void row(GridPane form, String text, Node field) {
        var label = new Label(text);
        label.setMinWidth(USE_PREF_SIZE);
        label.setLabelFor(field);
        form.addRow(form.getRowCount(), label, field);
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
