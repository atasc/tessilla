package app.tessera;

import app.tessera.profile.ProfileStore;
import app.tessera.profile.RouteResolver;
import app.tessera.profile.SessionCatalog;
import app.tessera.settings.Command;
import app.tessera.settings.Settings;
import app.tessera.settings.SettingsStore;
import app.tessera.ssh.SshEnvironment;
import app.tessera.terminal.Appearance;
import app.tessera.terminal.LocalTerminal;
import app.tessera.terminal.TerminalSession;
import app.tessera.ui.AppIcon;
import app.tessera.ui.CredentialsPane;
import app.tessera.ui.HostsPane;
import app.tessera.ui.SettingsPane;
import app.tessera.ui.WorkspaceView;
import app.tessera.vault.AutoLock;
import app.tessera.vault.Vault;
import app.tessera.workspace.LayoutStore;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.input.InputEvent;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.Optional;
import java.util.function.Consumer;

/** Application entry point: creates the services and the main window. */
public final class TesseraApp extends Application {

    private static final Logger LOG = LoggerFactory.getLogger(TesseraApp.class);
    private static final javafx.util.Duration LOCK_CHECK = javafx.util.Duration.seconds(5);
    private static final javafx.util.Duration LAYOUT_SAVE_DELAY = javafx.util.Duration.seconds(1);

    static void main(String[] args) {
        launch(TesseraApp.class, args);
    }

    private final Vault vault = new Vault(Vault.defaultFile());
    private final SessionCatalog sessions = new SessionCatalog(LocalTerminal::openShell,
            () -> ProfileStore.open(ProfileStore.defaultFile()).hosts(), new RouteResolver(vault),
            SshEnvironment.ofUser());
    private final LayoutStore layout = new LayoutStore(LayoutStore.defaultFile());
    private final PauseTransition saveLayout = new PauseTransition(LAYOUT_SAVE_DELAY);
    private final AutoLock autoLock =
            new AutoLock(vault, lockAfter(Settings.DEFAULT), InstantSource.system(), Platform::runLater);
    private final SettingsStore settingsStore = new SettingsStore(SettingsStore.defaultFile());
    private Settings settings = Settings.DEFAULT;
    private Stage settingsWindow;
    private Stage hostsWindow;
    private Stage credentialsWindow;
    private Consumer<TerminalSession.Factory> open;

    @Override
    public void start(Stage stage) {
        var workspace = new WorkspaceView(sessions.local(), Appearance.defaults(),
                question -> confirm(stage, question, "Chiudi"),
                stage::close);
        open = workspace::openTab;

        workspace.addCommand(Command.HOSTS, () -> showHosts(stage));
        workspace.addCommand(Command.CREDENTIALS, () -> showCredentials(stage));
        var lock = workspace.addCommand(Command.LOCK_VAULT, vault::lock);
        workspace.addCommand(Command.SETTINGS, () -> showSettings(stage, workspace));
        lock.setDisable(true);
        vault.onChange(() -> {
            boolean unlocked = vault.state() == Vault.State.UNLOCKED;
            Platform.runLater(() -> lock.setDisable(!unlocked));
        });
        startAutomaticLock();
        prepare(stage);
        var settingsProblem = loadSettings();
        applySettings(workspace);

        stage.setTitle("Tessera");
        stage.setScene(new Scene(workspace, 1100, 720));
        stage.setOnCloseRequest(event -> {
            if (!workspace.confirmClose()) {
                event.consume();
            }
        });
        stage.setOnHidden(_ -> {
            saveLayout.stop();
            saveLayout(workspace);
            layout.close();
            workspace.close();
            vault.lock();
        });
        stage.show();
        openLayout(workspace);
        LOG.info("Tessera started");
        settingsProblem.ifPresent(problem -> showError(stage, "Impossibile leggere le impostazioni",
                problem + "\n\nTessera usa quelle predefinite. Il file non è stato modificato."));
    }

    private void showHosts(Stage owner) {
        if (hostsWindow != null) {
            hostsWindow.toFront();
            hostsWindow.requestFocus();
            return;
        }
        ProfileStore store;
        try {
            // Opened every time, so that a file fixed by hand works without a restart.
            store = ProfileStore.open(ProfileStore.defaultFile());
        } catch (IOException e) {
            LOG.warn("Could not read the hosts", e);
            showError(owner, "Impossibile leggere gli host salvati",
                    e.getMessage() + "\n\nIl file non è stato modificato.");
            return;
        }
        var window = new Stage();
        hostsWindow = window;
        var hosts = new HostsPane(store, System.getProperty("user.name"), () -> chooseKey(window),
                vault::credentials, () -> showCredentials(owner),
                question -> confirm(window, question, "Elimina"),
                profile -> connect(owner, sessions.saved(profile)),
                host -> connect(owner, sessions.quick(host)));
        window.initOwner(owner);
        window.setTitle("Host SSH - Tessera");
        window.setScene(new Scene(hosts, 620, 560));
        window.setOnHidden(_ -> hostsWindow = null);
        prepare(window);
        window.show();
    }

    private void showCredentials(Stage owner) {
        if (credentialsWindow != null) {
            credentialsWindow.toFront();
            credentialsWindow.requestFocus();
            return;
        }
        var window = new Stage();
        credentialsWindow = window;
        var credentials = new CredentialsPane(vault,
                id -> ProfileStore.open(ProfileStore.defaultFile()).usersOf(id),
                System.getProperty("user.name"), () -> chooseKey(window),
                question -> confirm(window, question, "Elimina"));
        window.initOwner(owner);
        window.setTitle("Credenziali - Tessera");
        window.setScene(new Scene(credentials, 620, 520));
        window.setOnHidden(_ -> {
            credentials.close();
            credentialsWindow = null;
        });
        prepare(window);
        window.show();
    }

    private void showSettings(Stage owner, WorkspaceView workspace) {
        if (settingsWindow != null) {
            settingsWindow.toFront();
            settingsWindow.requestFocus();
            return;
        }
        var window = new Stage();
        settingsWindow = window;
        var pane = new SettingsPane(settings, Appearance.fixedWidthFonts(), changed -> {
            settingsStore.save(changed);
            settings = changed;
            applySettings(workspace);
            saveLayout(workspace);
        }, window::close);
        window.initOwner(owner);
        window.setTitle("Impostazioni - Tessera");
        window.setScene(new Scene(pane, 620, 620));
        window.setOnHidden(_ -> settingsWindow = null);
        prepare(window);
        window.show();
    }

    /** Opens the previous tabs and panes, or a new tab, and starts saving the changes. */
    private void openLayout(WorkspaceView workspace) {
        if (settings.restoreLayout()) {
            try {
                layout.load().ifPresent(saved -> workspace.restore(saved, sessions::restore));
            } catch (IllegalArgumentException e) {
                LOG.warn("The saved layout is not valid: {}", e.getMessage());
            }
        }
        if (workspace.workspace().tabs().isEmpty()) {
            workspace.newTab();
        }
        saveLayout.setOnFinished(_ -> saveLayout(workspace));
        workspace.setOnChange(saveLayout::playFromStart);
    }

    private void saveLayout(WorkspaceView workspace) {
        if (settings.restoreLayout()) {
            layout.save(workspace.save());
        } else {
            layout.clear();
        }
    }

    /** Returns what went wrong, if the default settings must be used. */
    private Optional<String> loadSettings() {
        try {
            settings = settingsStore.load();
            return Optional.empty();
        } catch (IOException e) {
            LOG.warn("Could not read the settings", e);
            return Optional.of(e.getMessage());
        }
    }

    private void applySettings(WorkspaceView workspace) {
        workspace.apply(settings);
        autoLock.setLimit(lockAfter(settings));
    }

    private static Duration lockAfter(Settings settings) {
        return Duration.ofMinutes(settings.lockMinutes());
    }

    private static void showError(Stage owner, String header, String text) {
        var alert = new Alert(Alert.AlertType.ERROR, text);
        alert.initOwner(owner);
        alert.setTitle("Tessera");
        alert.setHeaderText(header);
        alert.showAndWait();
    }

    /** Gives a window its icon, and counts what the user does in it as use of Tessera. */
    private void prepare(Stage window) {
        AppIcon.apply(window);
        window.addEventFilter(InputEvent.ANY, _ -> autoLock.touch());
    }

    /** Locks the vault when Tessera is not used. Open SSH sessions are not affected. */
    private void startAutomaticLock() {
        var check = new Timeline(new KeyFrame(LOCK_CHECK, _ -> {
            if (autoLock.check()) {
                LOG.info("Vault locked after {} minutes without use", settings.lockMinutes());
            }
        }));
        check.setCycleCount(Animation.INDEFINITE);
        check.play();
    }

    private void connect(Stage owner, TerminalSession.Factory session) {
        hostsWindow.close();
        owner.requestFocus();
        open.accept(session);
    }

    private static Optional<Path> chooseKey(Stage owner) {
        var chooser = new FileChooser();
        chooser.setTitle("Scegli la chiave privata");
        var directory = Path.of(System.getProperty("user.home"), ".ssh");
        if (Files.isDirectory(directory)) {
            chooser.setInitialDirectory(directory.toFile());
        }
        return Optional.ofNullable(chooser.showOpenDialog(owner)).map(File::toPath);
    }

    private static boolean confirm(Stage owner, String question, String action) {
        var proceed = new ButtonType(action, ButtonBar.ButtonData.OK_DONE);
        var keep = new ButtonType("Annulla", ButtonBar.ButtonData.CANCEL_CLOSE);
        var alert = new Alert(Alert.AlertType.CONFIRMATION, question, proceed, keep);
        alert.initOwner(owner);
        alert.setTitle("Tessera");
        alert.setHeaderText(null);
        // Enter must not confirm by accident.
        ((Button) alert.getDialogPane().lookupButton(proceed)).setDefaultButton(false);
        ((Button) alert.getDialogPane().lookupButton(keep)).setDefaultButton(true);
        return alert.showAndWait().filter(proceed::equals).isPresent();
    }
}
