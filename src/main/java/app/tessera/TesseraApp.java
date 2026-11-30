package app.tessera;

import app.tessera.profile.ProfileStore;
import app.tessera.ssh.SshEnvironment;
import app.tessera.ssh.SshRoute;
import app.tessera.ssh.SshTerminal;
import app.tessera.terminal.Appearance;
import app.tessera.terminal.LocalTerminal;
import app.tessera.ui.HostsPane;
import app.tessera.ui.WorkspaceView;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.BiConsumer;

/** Application entry point: creates the services and the main window. */
public final class TesseraApp extends Application {

    private static final Logger LOG = LoggerFactory.getLogger(TesseraApp.class);

    static void main(String[] args) {
        launch(TesseraApp.class, args);
    }

    private final SshEnvironment sshEnvironment = SshEnvironment.ofUser();
    private Stage hostsWindow;
    private BiConsumer<SshRoute, String> openRoute;

    @Override
    public void start(Stage stage) {
        var workspace = new WorkspaceView((columns, rows, _) -> LocalTerminal.openShell(columns, rows),
                Appearance.defaults(), question -> confirm(stage, question, "Chiudi"),
                () -> showHosts(stage), stage::close);
        openRoute = (route, title) -> workspace.openTab(SshTerminal.factory(route, sshEnvironment, title));

        stage.setTitle("Tessera");
        stage.setScene(new Scene(workspace, 1100, 720));
        stage.setOnCloseRequest(event -> {
            if (!workspace.confirmClose()) {
                event.consume();
            }
        });
        stage.setOnHidden(_ -> workspace.close());
        stage.show();
        workspace.newTab();
        LOG.info("Tessera started");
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
            alert.setHeaderText("Impossibile leggere gli host salvati");
            alert.showAndWait();
            return;
        }
        var window = new Stage();
        hostsWindow = window;
        var hosts = new HostsPane(store, System.getProperty("user.name"), () -> chooseKey(window),
                question -> confirm(window, question, "Elimina"), (route, title) -> {
                    window.close();
                    owner.requestFocus();
                    openRoute.accept(route, title);
                });
        window.initOwner(owner);
        window.setTitle("Host SSH - Tessera");
        window.setScene(new Scene(hosts, 620, 560));
        window.setOnHidden(_ -> hostsWindow = null);
        window.show();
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
