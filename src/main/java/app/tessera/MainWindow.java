package app.tessera;

import app.tessera.ui.WorkspaceView;
import app.tessera.vault.Vault;
import javafx.stage.Stage;

/**
 * One main window.
 *
 * @param vaultChanges notifications that end with the window
 */
record MainWindow(Stage stage, WorkspaceView workspace, Vault.Subscription vaultChanges) {
}
