package app.tessera.ui;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;

import static app.tessera.i18n.Texts.tr;

/** The content of the settings window: preferences, colors, credentials, backups and synchronization. */
public final class SettingsTabs extends TabPane {

    private final CredentialsPane credentials;
    private final Tab preferencesTab;
    private final Tab credentialsTab;

    public SettingsTabs(SettingsPane preferences, ColorsPane colors, CredentialsPane credentials, BackupPane backup,
                        CloudPane cloud) {
        this.credentials = credentials;
        preferencesTab = new Tab(tr("settingsTabs.preferences"), preferences);
        credentialsTab = new Tab(tr("settingsTabs.credentials"), credentials);
        getTabs().addAll(preferencesTab, new Tab(tr("settingsTabs.colors"), colors), credentialsTab,
                new Tab(tr("settingsTabs.backup"), backup),
                new Tab(tr("settingsTabs.cloud"), cloud));
        setTabClosingPolicy(TabClosingPolicy.UNAVAILABLE);
    }

    public void showPreferences() {
        getSelectionModel().select(preferencesTab);
    }

    /** Shows the credentials, ready to type the master password if it is needed. */
    public void showCredentials() {
        getSelectionModel().select(credentialsTab);
        // The fields of a tab can have the focus only after it is shown.
        Platform.runLater(() -> credentials.lookupAll(".password-field").stream().findFirst()
                .ifPresent(Node::requestFocus));
    }
}
