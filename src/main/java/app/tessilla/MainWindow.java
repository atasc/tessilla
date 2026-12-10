package app.tessilla;

import app.tessilla.ui.WorkspaceView;
import app.tessilla.vault.Vault;
import javafx.stage.Stage;

/**
 * One main window.
 *
 * @param vaultChanges notifications that end with the window
 * @param plugins      the window as plugins see it
 */
record MainWindow(Stage stage, WorkspaceView workspace, Vault.Subscription vaultChanges, PluginWindow plugins) {
}
