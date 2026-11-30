package app.tessera.ui;

import app.tessera.files.RemoteFile;
import app.tessera.importing.HostImporter;
import app.tessera.importing.ImportResult;
import app.tessera.importing.ImportedHost;
import app.tessera.importing.SshConfigReader;
import app.tessera.importing.TabbyConfig;
import app.tessera.profile.ProfileStore;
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
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Imports hosts from other programs. Nothing is saved until the user has seen and chosen them. */
final class ImportPane extends BorderPane {

    private static final Logger LOG = LoggerFactory.getLogger(ImportPane.class);

    private interface Task<T> {
        T run() throws IOException;
    }

    private final Vault vault;
    private final HostImporter importer;
    private final Path home;
    private final String localUser;
    private final Supplier<Optional<Path>> fileChooser;
    private final Consumer<String> onDone;
    private final Runnable onCancel;
    private final Label error = wrapped("");

    /**
     * @param home        home folder, where the usual files are
     * @param fileChooser lets the user pick the configuration of Tabby
     * @param onDone      called after the import, with a summary
     */
    ImportPane(ProfileStore store, Vault vault, Path home, String localUser,
               Supplier<Optional<Path>> fileChooser, Consumer<String> onDone, Runnable onCancel) {
        this.vault = vault;
        this.home = home;
        this.localUser = localUser;
        this.fileChooser = fileChooser;
        this.onDone = onDone;
        this.onCancel = onCancel;
        importer = new HostImporter(store, vault);
        error.setId("import-error");
        error.getStyleClass().add("form-error");
        error.managedProperty().bind(error.textProperty().isNotEmpty());
        setBottom(error);
        showSources();
    }

    private void showSources() {
        show(title("Importa host"),
                wrapped("Gli host vengono copiati. Le modifiche successive ai file originali non cambiano quelli "
                        + "importati, e Tessera non modifica i file originali."),
                button("Da ~/.ssh/config", "import-ssh", () -> perform(
                        () -> SshConfigReader.read(home.resolve(".ssh/config"), home, localUser), this::showHosts)),
                button("Da Tabby", "import-tabby", () -> loadTabby(TabbyConfig.defaultFile(home))),
                button("Da un altro file di Tabby…", "import-tabby-file", () ->
                        fileChooser.get().ifPresent(this::loadTabby)),
                buttons(cancel()));
    }

    private void loadTabby(Path file) {
        perform(() -> TabbyConfig.load(file), config -> {
            if (config.hasVault()) {
                showPassphrase(config);
            } else {
                readTabby(config, Optional.empty());
            }
        });
    }

    private void readTabby(TabbyConfig config, Optional<String> passphrase) {
        perform(() -> config.read(passphrase, localUser), this::showHosts);
    }

    private void showPassphrase(TabbyConfig config) {
        var field = new PasswordField();
        field.setId("import-passphrase");
        var read = button("Continua", "import-unlock", () -> {
            var passphrase = field.getText();
            field.clear();
            readTabby(config, Optional.of(passphrase));
        });
        read.setDefaultButton(true);
        var actions = buttons(cancel());
        if (!config.isEncrypted()) {
            actions.getChildren().add(button("Senza password", "import-skip", () -> {
                field.clear();
                readTabby(config, Optional.empty());
            }));
        }
        actions.getChildren().add(read);
        show(title("Vault di Tabby"),
                wrapped(config.isEncrypted()
                        ? "La configurazione di Tabby è cifrata. La passphrase serve solo per leggerla e non viene "
                        + "salvata."
                        : "Per importare anche le password serve la passphrase del vault di Tabby, che non viene "
                        + "salvata. Senza, importi solo gli host."),
                new Label("Passphrase del vault di Tabby"), field, actions);
        field.requestFocus();
    }

    private void showHosts(ImportResult result) {
        Map<ImportedHost, CheckBox> choices = new LinkedHashMap<>();
        var rows = new VBox(8);
        for (var host : result.hosts()) {
            boolean saved = importer.isSaved(host);
            var choice = new CheckBox(RemoteFile.visible(host.name()) + "   " + host.user() + "@" + host.host()
                    + ":" + host.port() + (saved ? "   (già presente)" : ""));
            choice.setMnemonicParsing(false);
            // Jump hosts written as an address are only useful to the hosts that need them.
            choice.setSelected(!saved && !host.key().startsWith("jump:"));
            choices.put(host, choice);
            var row = new VBox(2, choice);
            details(host, result.hosts()).forEach(text -> {
                var detail = wrapped(text);
                detail.getStyleClass().add("import-detail");
                row.getChildren().add(detail);
            });
            rows.getChildren().add(row);
        }
        if (result.hosts().isEmpty()) {
            rows.getChildren().add(new Label("Nessun host da importare"));
        }
        if (!result.warnings().isEmpty()) {
            rows.getChildren().add(title("Da sapere"));
            result.warnings().forEach(text -> rows.getChildren().add(wrapped("• " + RemoteFile.visible(text))));
        }
        var scroll = new ScrollPane(rows);
        scroll.setFitToWidth(true);
        scroll.setId("import-list");
        VBox.setVgrow(scroll, Priority.ALWAYS);

        boolean found = result.hosts().stream().anyMatch(host -> host.password().isPresent());
        var passwords = new CheckBox("Importa anche le password nel vault di Tessera");
        passwords.setId("import-passwords");
        passwords.setVisible(found);
        passwords.setManaged(found);
        boolean unlocked = vault.state() == Vault.State.UNLOCKED;
        passwords.setSelected(unlocked);
        passwords.setDisable(!unlocked);
        var locked = wrapped("Per importare le password, crea o sblocca il vault di Tessera e ripeti l'importazione.");
        locked.setVisible(found && !unlocked);
        locked.setManaged(found && !unlocked);

        var save = button("Importa", "import-save", () -> save(choices, result.hosts(),
                found && passwords.isSelected()));
        save.setDisable(result.hosts().isEmpty());
        show(title("Scegli gli host"), scroll, passwords, locked, buttons(cancel(), save));
    }

    private static List<String> details(ImportedHost host, List<ImportedHost> all) {
        var details = new ArrayList<String>();
        all.stream().filter(other -> other.key().equals(host.jumpKey())).findFirst()
                .ifPresent(jump -> details.add("Jump host: " + RemoteFile.visible(jump.name())));
        for (var forward : host.forwards()) {
            details.add(forward.label() + (forward.reachableByOthers()
                    ? " (forse raggiungibile da altri computer)" : ""));
        }
        details.addAll(host.notes());
        return details;
    }

    private void save(Map<ImportedHost, CheckBox> choices, List<ImportedHost> available, boolean withPasswords) {
        var chosen = choices.entrySet().stream().filter(entry -> entry.getValue().isSelected())
                .map(Map.Entry::getKey).toList();
        if (chosen.isEmpty()) {
            error.setText("Scegli almeno un host");
            return;
        }
        error.setText("");
        try {
            // Quick, and the store must be used on this thread.
            var summary = importer.save(chosen, available, withPasswords);
            onDone.accept("Host importati: " + summary.hosts()
                    + (summary.jumps() > 0 ? ", jump host aggiunti: " + summary.jumps() : "")
                    + (summary.credentials() > 0 ? ", credenziali: " + summary.credentials() : ""));
        } catch (IOException | IllegalArgumentException e) {
            LOG.warn("Import failed: {}", e.getClass().getSimpleName());
            error.setText("Non è stato importato nulla: " + e.getMessage());
        }
    }

    /** Reads files, and may derive a key, on another thread. */
    private <T> void perform(Task<T> task, Consumer<T> onResult) {
        error.setText("");
        var page = getCenter();
        page.setDisable(true);
        Thread.ofVirtual().name("import").start(() -> {
            try {
                var result = task.run();
                answer(page, () -> onResult.accept(result));
            } catch (NoSuchFileException e) {
                answer(page, () -> error.setText("Non esiste: " + e.getFile()));
            } catch (IOException | RuntimeException e) {
                // The message is meant for the user. The cause could quote the file, so it is not logged.
                LOG.warn("Could not read the hosts to import: {}", e.getClass().getSimpleName());
                var text = e instanceof IOException ? e.getMessage() : "Il file non è valido";
                answer(page, () -> error.setText(text));
            }
        });
    }

    private void answer(Node page, Runnable action) {
        Platform.runLater(() -> {
            page.setDisable(false);
            if (getCenter() == page) {
                action.run();
            }
        });
    }

    private void show(Node... nodes) {
        error.setText("");
        setCenter(new VBox(12, nodes));
    }

    private Button cancel() {
        var cancel = button("Annulla", "import-cancel", onCancel);
        cancel.setCancelButton(true);
        return cancel;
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
