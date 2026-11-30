package app.tessera;

import app.tessera.profile.ProfileStore;
import app.tessera.profile.RouteResolver;
import app.tessera.settings.Settings;
import app.tessera.settings.Theme;
import app.tessera.ssh.SshEnvironment;
import app.tessera.ssh.SshRoute;
import app.tessera.ssh.SshTerminal;
import app.tessera.terminal.Appearance;
import app.tessera.terminal.LocalTerminal;
import app.tessera.ui.CredentialsPane;
import app.tessera.ui.HostsPane;
import app.tessera.ui.Themes;
import app.tessera.ui.WorkspaceView;
import app.tessera.vault.AutoLock;
import app.tessera.vault.Vault;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.input.InputEvent;
import javafx.scene.input.KeyCode;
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
import java.util.function.BiConsumer;

/** Application entry point: creates the services and the main window. */
public final class TesseraApp extends Application {

    private static final Logger LOG = LoggerFactory.getLogger(TesseraApp.class);
    private static final Duration LOCK_AFTER = Duration.ofMinutes(15);
    private static final javafx.util.Duration LOCK_CHECK = javafx.util.Duration.seconds(5);

    static void main(String[] args) {
        launch(TesseraApp.class, args);
    }

    private final SshEnvironment sshEnvironment = SshEnvironment.ofUser();
    private final Vault vault = new Vault(Vault.defaultFile());
    private final RouteResolver routes = new RouteResolver(vault);
    private final AutoLock autoLock =
            new AutoLock(vault, LOCK_AFTER, InstantSource.system(), Platform::runLater);
    private final Themes themes = new Themes();
    private Stage hostsWindow;
    private Stage credentialsWindow;
    private BiConsumer<SshTerminal.RouteSource, String> open;

    @Override
    public void start(Stage stage) {
        loadTheme();
        var workspace = new WorkspaceView((columns, rows, _) -> LocalTerminal.openShell(columns, rows),
                Appearance.defaults(), question -> confirm(stage, question, "Chiudi"),
                stage::close);
        open = (route, title) -> workspace.openTab(SshTerminal.factory(route, sshEnvironment, title));

        workspace.addCommand("Host SSH", KeyCode.H, () -> showHosts(stage));
        workspace.addCommand("Credenziali", KeyCode.K, () -> showCredentials(stage));
        var lock = workspace.addCommand("Blocca vault", KeyCode.L, vault::lock);
        lock.setDisable(true);
        vault.onChange(() -> {
            boolean unlocked = vault.state() == Vault.State.UNLOCKED;
            Platform.runLater(() -> lock.setDisable(!unlocked));
        });
        workspace.addMenu("Tema", () -> themes.menu(theme -> chooseTheme(stage, theme)));
        startAutomaticLock();
        trackUse(stage);

        stage.setTitle("Tessera");
        stage.setScene(themes.install(new Scene(workspace, 1100, 720)));
        stage.setOnCloseRequest(event -> {
            if (!workspace.confirmClose()) {
                event.consume();
            }
        });
        stage.setOnHidden(_ -> {
            workspace.close();
            vault.lock();
        });
        stage.show();
        workspace.newTab();
        LOG.info("Tessera started");
    }

    private void loadTheme() {
        try {
            themes.set(Settings.load(Settings.defaultFile()).theme());
        } catch (IOException e) {
            LOG.warn("Could not read the settings, using the default ones", e);
        }
    }

    private void chooseTheme(Stage owner, Theme theme) {
        themes.set(theme);
        try {
            Settings.load(Settings.defaultFile()).withTheme(theme).save(Settings.defaultFile());
        } catch (IOException e) {
            LOG.warn("Could not save the theme", e);
            var alert = new Alert(Alert.AlertType.ERROR,
                    e.getMessage() + "\n\nIl tema resta attivo fino alla chiusura di Tessera.");
            alert.initOwner(owner);
            themes.install(alert.getDialogPane().getScene());
            alert.setHeaderText("Impossibile salvare il tema");
            alert.showAndWait();
        }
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
            var alert = new Alert(Alert.AlertType.ERROR, e.getMessage() + "\n\nIl file non è stato modificato.");
            alert.initOwner(owner);
            themes.install(alert.getDialogPane().getScene());
            alert.setHeaderText("Impossibile leggere gli host salvati");
            alert.showAndWait();
            return;
        }
        var window = new Stage();
        hostsWindow = window;
        var hosts = new HostsPane(store, System.getProperty("user.name"), () -> chooseKey(window),
                vault::credentials, () -> showCredentials(owner),
                question -> confirm(window, question, "Elimina"),
                profile -> {
                    var jump = Optional.ofNullable(profile.jump()).flatMap(store::find);
                    connect(owner, prompts -> routes.resolve(profile, jump, prompts), profile.name());
                },
                host -> connect(owner, _ -> SshRoute.direct(host), host.label()));
        window.initOwner(owner);
        window.setTitle("Host SSH - Tessera");
        window.setScene(themes.install(new Scene(hosts, 620, 560)));
        window.setOnHidden(_ -> hostsWindow = null);
        trackUse(window);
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
        window.setScene(themes.install(new Scene(credentials, 620, 520)));
        window.setOnHidden(_ -> {
            credentials.close();
            credentialsWindow = null;
        });
        trackUse(window);
        window.show();
    }

    private void trackUse(Stage window) {
        window.addEventFilter(InputEvent.ANY, _ -> autoLock.touch());
    }

    /** Locks the vault when Tessera is not used. Open SSH sessions are not affected. */
    private void startAutomaticLock() {
        var check = new Timeline(new KeyFrame(LOCK_CHECK, _ -> {
            if (autoLock.check()) {
                LOG.info("Vault locked after {} minutes without use", LOCK_AFTER.toMinutes());
            }
        }));
        check.setCycleCount(Animation.INDEFINITE);
        check.play();
    }

    private void connect(Stage owner, SshTerminal.RouteSource route, String title) {
        hostsWindow.close();
        owner.requestFocus();
        open.accept(route, title);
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

    private boolean confirm(Stage owner, String question, String action) {
        var proceed = new ButtonType(action, ButtonBar.ButtonData.OK_DONE);
        var keep = new ButtonType("Annulla", ButtonBar.ButtonData.CANCEL_CLOSE);
        var alert = new Alert(Alert.AlertType.CONFIRMATION, question, proceed, keep);
        alert.initOwner(owner);
        themes.install(alert.getDialogPane().getScene());
        alert.setTitle("Tessera");
        alert.setHeaderText(null);
        // Enter must not confirm by accident.
        ((Button) alert.getDialogPane().lookupButton(proceed)).setDefaultButton(false);
        ((Button) alert.getDialogPane().lookupButton(keep)).setDefaultButton(true);
        return alert.showAndWait().filter(proceed::equals).isPresent();
    }
}
