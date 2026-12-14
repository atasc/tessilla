package app.tessilla.ui;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;

import static app.tessilla.i18n.Texts.tr;

/**
 * The content of the settings window: preferences, colors, editors, credentials, backups and synchronization.
 */
public final class SettingsTabs extends TabPane {

  private final CredentialsPane credentials;
  private final Tab preferencesTab;
  private final Tab credentialsTab;
  private final Tab editorsTab;

  public SettingsTabs(SettingsPane preferences, ColorsPane colors, EditorsPane editors, CredentialsPane credentials,
                      BackupPane backup, CloudPane cloud) {
    this.credentials = credentials;
    preferencesTab = new Tab(tr("settingsTabs.preferences"), preferences);
    credentialsTab = new Tab(tr("settingsTabs.credentials"), credentials);
    editorsTab = new Tab(tr("settingsTabs.editors"), editors);
    getTabs().addAll(preferencesTab, new Tab(tr("settingsTabs.colors"), colors), editorsTab, credentialsTab,
        new Tab(tr("settingsTabs.backup"), backup),
        new Tab(tr("settingsTabs.cloud"), cloud));
    setTabClosingPolicy(TabClosingPolicy.UNAVAILABLE);
  }

  /**
   * Adds the page that lets assistants use Tessilla.
   */
  public void addAssistants(McpPane assistants) {
    getTabs().add(new Tab(tr("settingsTabs.assistants"), assistants));
  }

  public void addPlugins(PluginsPane plugins) {
    getTabs().add(new Tab(tr("settingsTabs.plugins"), plugins));
  }

  /**
   * Adds a page of a plugin, after those of Tessilla.
   */
  public void addPage(String title, Node page) {
    // The background of the page of Tessilla, or the window shows through its margins.
    page.getStyleClass().add("plugin-page");
    getTabs().add(new Tab(title, page));
  }

  public void showPreferences() {
    getSelectionModel().select(preferencesTab);
  }

  public void showEditors() {
    getSelectionModel().select(editorsTab);
  }

  /**
   * Shows the credentials, ready to type the master password if it is needed.
   */
  public void showCredentials() {
    getSelectionModel().select(credentialsTab);
    // The fields of a tab can have the focus only after it is shown.
    Platform.runLater(() -> credentials.lookupAll(".password-field").stream().findFirst()
        .ifPresent(Node::requestFocus));
  }
}
