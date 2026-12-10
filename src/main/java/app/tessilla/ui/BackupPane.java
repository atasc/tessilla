package app.tessilla.ui;

import app.tessilla.backup.Backup;
import app.tessilla.backup.BackupService;
import app.tessilla.backup.BackupService.Parts;
import app.tessilla.vault.Vault;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import static app.tessilla.i18n.Texts.tr;
import static app.tessilla.ui.Forms.button;
import static app.tessilla.ui.Forms.buttons;
import static app.tessilla.ui.Forms.title;
import static app.tessilla.ui.Forms.wrapped;

/** Exports and imports the data of Tessilla. The rules are in {@link BackupService}. */
public final class BackupPane extends BorderPane implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(BackupPane.class);

    private final BackupService service;
    private final Vault vault;
    private final Function<String, Optional<Path>> saveChooser;
    private final Supplier<Optional<Path>> openChooser;
    private final Vault.Subscription subscription;
    private final Label error = wrapped("");
    private final Label notice = wrapped("");
    /** Updates the page when the vault changes. */
    private Runnable refreshPage = () -> { };
    /** Forgets what was typed in the page. */
    private Runnable clearPage = () -> { };

    /**
     * @param saveChooser lets the user choose where to export, given the suggested name
     * @param openChooser lets the user choose the backup to import
     */
    public BackupPane(BackupService service, Vault vault, Function<String, Optional<Path>> saveChooser,
                      Supplier<Optional<Path>> openChooser) {
        this.service = service;
        this.vault = vault;
        this.saveChooser = saveChooser;
        this.openChooser = openChooser;
        error.setId("backup-error");
        Messages.message(error, Messages.Kind.ERROR);
        notice.setId("backup-notice");
        Messages.message(notice, Messages.Kind.SUCCESS);
        getStyleClass().add("hosts-pane");
        getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
        setBottom(new VBox(8, error, notice));
        subscription = vault.onChange(() -> Platform.runLater(() -> refreshPage.run()));
        showStart();
    }

    /** Stops following the vault and forgets what was typed. */
    @Override
    public void close() {
        subscription.close();
        clearPage.run();
    }

    private void showStart() {
        var settings = choice(tr("backupPane.settings"), "export-settings");
        var hosts = choice(tr("backupPane.hosts"), "export-hosts");
        var credentials = choice(tr("backupPane.vault"), "export-credentials");
        var sync = choice(tr("backupPane.sync"), "export-sync");
        settings.setSelected(true);
        hosts.setSelected(true);
        credentials.setSelected(vault.state() != Vault.State.MISSING);
        boolean hasSync = service.hasSync();
        sync.setSelected(hasSync);
        sync.setDisable(!hasSync);
        show(() -> credentials.setDisable(vault.state() == Vault.State.MISSING), () -> { },
                title(tr("backupPane.export")),
                wrapped(tr("backupPane.exportHelp")),
                settings, hosts, credentials, sync,
                wrapped(tr("backupPane.exportWarning")),
                buttons(button(tr("backupPane.exportButton"), "export-button", () -> export(new Parts(
                        settings.isSelected(), hosts.isSelected(), isChosen(credentials), isChosen(sync))))),
                title(tr("common.import")),
                wrapped(tr("backupPane.importHelp")),
                buttons(button(tr("backupPane.choose"), "import-button",
                        () -> openChooser.get().ifPresent(this::open))));
    }

    private void export(Parts parts) {
        clearMessages();
        try {
            // Created first, so the user chooses a file only if there is something to save.
            var backup = service.create(parts);
            var target = saveChooser.apply("tessilla-" + LocalDate.now() + Backup.EXTENSION);
            if (target.isPresent()) {
                backup.save(target.get());
                notice.setText(tr("backupPane.saved", target.get()));
            }
        } catch (IOException | IllegalArgumentException e) {
            showError(tr("backupPane.notExported", e.getMessage()), e);
        }
    }

    private void open(Path file) {
        clearMessages();
        try {
            showContents(file, Backup.load(file));
        } catch (IOException e) {
            showError(String.valueOf(e.getMessage()), e);
        }
    }

    private void showContents(Path file, Backup backup) {
        var settings = choice(tr("backupPane.replaceSettings"), "import-settings");
        var hosts = choice(tr("backupPane.hostCount", backup.hosts().map(list -> list.size()).orElse(0)),
                "import-hosts");
        var credentials = choice(tr("backupPane.credentials"), "import-credentials");
        settings.setSelected(backup.settings().isPresent());
        settings.setDisable(backup.settings().isEmpty());
        hosts.setSelected(backup.hosts().isPresent());
        hosts.setDisable(backup.hosts().isEmpty());
        credentials.setSelected(backup.vault().isPresent());
        var sync = choice(tr("backupPane.replaceSync"), "import-sync");
        sync.setSelected(backup.sync().isPresent());
        sync.setDisable(backup.sync().isEmpty());
        var vaultNote = wrapped("");
        vaultNote.setId("import-vault-note");
        var password = new PasswordField();
        password.setId("import-password");
        var passwordLabel = new Label(tr("backupPane.password"));
        passwordLabel.setLabelFor(password);
        var passwordNeeded = credentials.selectedProperty().and(credentials.disabledProperty().not());
        password.disableProperty().bind(passwordNeeded.not());
        var replace = choice(tr("backupPane.replace"), "import-replace");

        Runnable refresh = () -> {
            var state = vault.state();
            credentials.setDisable(backup.vault().isEmpty() || state == Vault.State.LOCKED);
            vaultNote.setText(backup.vault().isEmpty() ? tr("backupPane.noVault") : switch (state) {
                case MISSING -> tr("backupPane.vaultMissing");
                case LOCKED -> tr("backupPane.vaultLocked");
                case UNLOCKED -> tr("backupPane.vaultUnlocked");
            });
        };
        var cancel = button(tr("common.cancel"), "import-cancel", this::showStart);
        cancel.setCancelButton(true);
        var start = button(tr("common.import"), "import-start", () -> {
            var text = password.getText();
            password.clear();
            startImport(backup, new Parts(isChosen(settings), isChosen(hosts), isChosen(credentials),
                    isChosen(sync)), text, replace.isSelected());
        });
        show(refresh, password::clear,
                title(tr("backupPane.importTitle")), wrapped(file.toString()),
                settings, hosts, sync, credentials, vaultNote, passwordLabel, password, replace,
                wrapped(tr("backupPane.replaceHelp")),
                wrapped(tr(backup.sync().isPresent() ? "backupPane.syncHelp" : "backupPane.noSync")),
                wrapped(tr("backupPane.trustWarning")),
                buttons(cancel, start));
    }

    private void startImport(Backup backup, Parts parts, String password, boolean replace) {
        clearMessages();
        try {
            service.check(backup, parts, replace);
        } catch (IOException | IllegalArgumentException e) {
            showError(tr("backupPane.notImported", e.getMessage()), e);
            return;
        }
        if (!parts.credentials()) {
            finishImport(backup, parts, replace, Optional.empty());
            return;
        }
        // Deriving the key must not freeze the terminals.
        getCenter().setDisable(true);
        Thread.ofVirtual().name("backup").start(() -> {
            try {
                int count = service.importCredentials(backup, password, replace);
                // Goes on even if the window was closed meanwhile, because the user already confirmed.
                Platform.runLater(() -> finishImport(backup, parts, replace, Optional.of(count)));
            } catch (IOException | IllegalArgumentException e) {
                fail(e);
            } catch (OutOfMemoryError _) {
                fail(new IOException(tr("backupPane.noMemory")));
            }
        });
    }

    private void fail(Exception problem) {
        Platform.runLater(() -> {
            getCenter().setDisable(false);
            showError(tr("backupPane.notImported", problem.getMessage()), problem);
        });
    }

    /** @param credentials how many credentials were imported, if they were chosen */
    private void finishImport(Backup backup, Parts parts, boolean replace, Optional<Integer> credentials) {
        getCenter().setDisable(false);
        var done = new ArrayList<String>();
        credentials.ifPresent(count -> done.add(tr("backupPane.doneCredentials", count)));
        try {
            if (parts.hosts()) {
                done.add(tr("backupPane.doneHosts", service.importHosts(backup, replace)));
            }
            if (parts.settings()) {
                service.importSettings(backup);
                done.add(tr("backupPane.doneSettings"));
            }
            // After the credentials, which it uses.
            if (parts.sync()) {
                service.importSync(backup);
                done.add(tr("backupPane.doneSync"));
            }
        } catch (IOException | IllegalArgumentException e) {
            showError(done.isEmpty() ? tr("backupPane.notImported", e.getMessage())
                    : tr("backupPane.incomplete", String.join(", ", done), e.getMessage()), e);
            return;
        }
        showStart();
        notice.setText(tr("backupPane.done", String.join(", ", done)));
    }

    private void showError(String text, Exception problem) {
        // The cause could quote the file, so it is not logged.
        LOG.warn("Backup operation failed: {}", problem.getClass().getSimpleName());
        error.setText(text);
    }

    private void clearMessages() {
        error.setText("");
        notice.setText("");
    }

    private void show(Runnable refresh, Runnable clear, Node... nodes) {
        clearPage.run();
        clearPage = clear;
        refreshPage = refresh;
        refresh.run();
        clearMessages();
        var content = new VBox(10, nodes);
        content.getStyleClass().add("settings-content");
        var scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        setCenter(scroll);
    }

    private static boolean isChosen(CheckBox choice) {
        // Not isDisabled(), which is also true while the whole page is disabled.
        return choice.isSelected() && !choice.isDisable();
    }

    private static CheckBox choice(String text, String id) {
        var choice = new CheckBox(text);
        choice.setId(id);
        return choice;
    }
}
