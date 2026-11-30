package app.tessera.ui;

import app.tessera.backup.Backup;
import app.tessera.backup.BackupService;
import app.tessera.backup.BackupService.Parts;
import app.tessera.vault.Vault;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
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

/** Exports and imports the data of Tessera. The rules are in {@link BackupService}. */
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
        error.getStyleClass().add("form-error");
        error.managedProperty().bind(error.textProperty().isNotEmpty());
        notice.setId("backup-notice");
        notice.managedProperty().bind(notice.textProperty().isNotEmpty());
        getStyleClass().add("hosts-pane");
        getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
        setBottom(new VBox(error, notice));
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
        var settings = choice("Preferenze", "export-settings");
        var hosts = choice("Host SSH", "export-hosts");
        var credentials = choice("Vault con le credenziali", "export-credentials");
        settings.setSelected(true);
        hosts.setSelected(true);
        credentials.setSelected(vault.state() != Vault.State.MISSING);
        show(() -> credentials.setDisable(vault.state() == Vault.State.MISSING), () -> { },
                title("Esporta"),
                wrapped("Salva i dati scelti in un solo file."),
                settings, hosts, credentials,
                wrapped("Il vault resta cifrato: per importarlo servirà la password principale di adesso, anche se "
                        + "poi la cambi. Preferenze e host non sono cifrati. I file delle chiavi SSH non sono "
                        + "compresi."),
                buttons(button("Esporta…", "export-button", () -> export(new Parts(
                        settings.isSelected(), hosts.isSelected(), isChosen(credentials))))),
                title("Importa"),
                wrapped("Aggiunge i dati di un backup a quelli presenti, senza eliminare host o credenziali. Prima "
                        + "di importare, vedrai che cosa contiene."),
                buttons(button("Scegli il backup…", "import-button", () -> openChooser.get().ifPresent(this::open))));
    }

    private void export(Parts parts) {
        clearMessages();
        try {
            // Created first, so the user chooses a file only if there is something to save.
            var backup = service.create(parts);
            var target = saveChooser.apply("tessera-" + LocalDate.now() + Backup.EXTENSION);
            if (target.isPresent()) {
                backup.save(target.get());
                notice.setText("Backup salvato: " + target.get());
            }
        } catch (IOException | IllegalArgumentException e) {
            showError("Non è stato esportato nulla: ", e);
        }
    }

    private void open(Path file) {
        clearMessages();
        try {
            showContents(file, Backup.load(file));
        } catch (IOException e) {
            showError("", e);
        }
    }

    private void showContents(Path file, Backup backup) {
        var settings = choice("Preferenze (sostituiscono quelle attuali)", "import-settings");
        var hosts = choice("Host SSH (" + backup.hosts().map(list -> list.size()).orElse(0) + ")", "import-hosts");
        var credentials = choice("Credenziali del vault", "import-credentials");
        settings.setSelected(backup.settings().isPresent());
        settings.setDisable(backup.settings().isEmpty());
        hosts.setSelected(backup.hosts().isPresent());
        hosts.setDisable(backup.hosts().isEmpty());
        credentials.setSelected(backup.vault().isPresent());
        var vaultNote = wrapped("");
        vaultNote.setId("import-vault-note");
        var password = new PasswordField();
        password.setId("import-password");
        var passwordLabel = new Label("Password principale del backup");
        passwordLabel.setLabelFor(password);
        var passwordNeeded = credentials.selectedProperty().and(credentials.disabledProperty().not());
        password.disableProperty().bind(passwordNeeded.not());
        var replace = choice("Sostituisci gli host e le credenziali già presenti", "import-replace");

        Runnable refresh = () -> {
            var state = vault.state();
            credentials.setDisable(backup.vault().isEmpty() || state == Vault.State.LOCKED);
            vaultNote.setText(backup.vault().isEmpty() ? "Il backup non contiene il vault." : switch (state) {
                case MISSING -> "Verrà creato un vault con la password principale del backup.";
                case LOCKED -> "Per importare le credenziali, sblocca il vault nella scheda Credenziali.";
                case UNLOCKED -> "Le credenziali verranno aggiunte al vault, che mantiene la sua password "
                        + "principale.";
            });
        };
        var cancel = button("Annulla", "import-cancel", this::showStart);
        cancel.setCancelButton(true);
        var start = button("Importa", "import-start", () -> {
            var text = password.getText();
            password.clear();
            startImport(backup, new Parts(isChosen(settings), isChosen(hosts), isChosen(credentials)), text,
                    replace.isSelected());
        });
        show(refresh, password::clear,
                title("Importa il backup"), wrapped(file.toString()),
                settings, hosts, credentials, vaultNote, passwordLabel, password, replace,
                wrapped("Senza questa opzione, gli host e le credenziali già presenti restano come sono. Gli host "
                        + "che usano una credenziale funzionano solo se è nel vault."),
                wrapped("Importa solo backup di cui ti fidi: gli host possono contenere comandi da eseguire quando "
                        + "ti connetti."),
                buttons(cancel, start));
    }

    private void startImport(Backup backup, Parts parts, String password, boolean replace) {
        clearMessages();
        try {
            service.check(backup, parts, replace);
        } catch (IOException | IllegalArgumentException e) {
            showError("Non è stato importato nulla: ", e);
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
                fail(new IOException("Memoria insufficiente per aprire il vault"));
            }
        });
    }

    private void fail(Exception problem) {
        Platform.runLater(() -> {
            getCenter().setDisable(false);
            showError("Non è stato importato nulla: ", problem);
        });
    }

    /** @param credentials how many credentials were imported, if they were chosen */
    private void finishImport(Backup backup, Parts parts, boolean replace, Optional<Integer> credentials) {
        getCenter().setDisable(false);
        var done = new ArrayList<String>();
        credentials.ifPresent(count -> done.add("credenziali: " + count));
        try {
            if (parts.hosts()) {
                done.add("host: " + service.importHosts(backup, replace));
            }
            if (parts.settings()) {
                service.importSettings(backup);
                done.add("preferenze");
            }
        } catch (IOException | IllegalArgumentException e) {
            showError(done.isEmpty() ? "Non è stato importato nulla: "
                    : "Importazione incompleta (" + String.join(", ", done) + "): ", e);
            return;
        }
        showStart();
        notice.setText("Importazione completata (" + String.join(", ", done) + ")");
    }

    private void showError(String prefix, Exception problem) {
        // The cause could quote the file, so it is not logged.
        LOG.warn("Backup operation failed: {}", problem.getClass().getSimpleName());
        error.setText(prefix + problem.getMessage());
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

    private static HBox buttons(Node... nodes) {
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var row = new HBox(8, spacer);
        row.getChildren().addAll(nodes);
        return row;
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

    private static Label wrapped(String text) {
        var label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(USE_PREF_SIZE);
        return label;
    }
}
