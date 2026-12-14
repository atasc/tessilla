package app.tessilla.ui;

import app.tessilla.backup.BackupService;
import app.tessilla.backup.TestData;
import app.tessilla.settings.ColorSettings;
import app.tessilla.settings.Settings;
import app.tessilla.settings.Theme;
import app.tessilla.sync.CloudSync;
import app.tessilla.sync.SyncStore;
import app.tessilla.testing.Fx;
import app.tessilla.testing.IsolatedInput;
import app.tessilla.vault.TestVaults;
import app.tessilla.vault.Vault;
import javafx.scene.Scene;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static app.tessilla.testing.Fx.run;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class SettingsTabsTest {

  private static final String PASSWORD = "password-principale";

  @TempDir
  Path directory;

  private final Themes themes = new Themes();
  private Vault vault;
  private CredentialsPane credentials;
  private BackupPane backup;
  private CloudPane cloud;
  private SettingsTabs tabs;
  private Stage stage;
  private IsolatedInput input;

  @BeforeAll
  static void startToolkit() throws Exception {
    Fx.start();
  }

  @BeforeEach
  void open() throws Exception {
    vault = TestVaults.at(directory.resolve("vault.json"));
    vault.create(PASSWORD);
    vault.lock();
    var data = new TestData(directory.resolve("data"));
    run(() -> {
      credentials = new CredentialsPane(vault, _ -> List.of(), "anna", _ -> Optional.empty(), _ -> true);
      backup = new BackupPane(new BackupService(data, vault), vault, _ -> Optional.empty(), Optional::empty);
      cloud = new CloudPane(new CloudSync(new SyncStore(directory.resolve("sync.json"),
          directory.resolve("sync-state.json")), vault, null, Runnable::run), vault, () -> {
      }, (_, _) -> true,
          () -> false);
      tabs = new SettingsTabs(new SettingsPane(Settings.DEFAULT, List.of(), _ -> {
      }, () -> {
      }),
          new ColorsPane(ColorSettings.DEFAULT, false, _ -> {
          }, _ -> true),
          new EditorsPane(app.tessilla.settings.EditorSettings.DEFAULT, List.of(), _ -> {
          }), credentials, backup,
          cloud);
      stage = new Stage();
      input = new IsolatedInput(stage);
      stage.setTitle("Tessilla UI test");
      stage.setScene(themes.install(new Scene(tabs, 620, 660)));
      stage.show();
    });
  }

  @AfterEach
  void close() throws Exception {
    run(() -> {
      credentials.close();
      backup.close();
      cloud.close();
      stage.close();
    });
  }

  @Test
  void showsTheRequestedTab() throws Exception {
    for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
      run(() -> themes.set(theme));
      run(tabs::showPreferences);
      Fx.save(Fx.snapshot(tabs), "settings-preferences-" + theme);
      assertEquals("Preferenze", selected());
      run(tabs::showCredentials);
      assertTrue(Fx.waitUntil(this::passwordFocused, 15_000), "the master password has no focus");
      Fx.save(Fx.snapshot(tabs), "settings-credentials-" + theme);
      assertEquals("Credenziali", selected());
    }
  }

  /**
   * A plugin leaves its page without a background: the window must not show through its margins.
   */
  @Test
  void giveTheirBackgroundToThePagesOfPlugins() throws Exception {
    var page = Fx.call(() -> {
      var pane = new javafx.scene.layout.BorderPane(new javafx.scene.control.Label("Account"));
      pane.setPadding(new javafx.geometry.Insets(12));
      tabs.addPage("Plugin", pane);
      tabs.getSelectionModel().selectLast();
      return pane;
    });
    for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
      run(() -> themes.set(theme));
      Fx.save(Fx.snapshot(tabs), "settings-plugin-" + theme);
      // The same as a page of Tessilla.
      var surface = Fx.call(() -> {
        var backup = (javafx.scene.layout.Region) tabs.getTabs().get(4).getContent();
        backup.applyCss();
        return backup.getBackground().getFills().getFirst().getFill();
      });
      assertEquals(surface, Fx.call(() -> page.getBackground() == null ? null
          : page.getBackground().getFills().getFirst().getFill()), "the page has no background");
    }
  }

  /**
   * As Tessilla shows them: in a tab of a main window, beside the terminals.
   */
  @Test
  void fitInATabOfTheWindow() throws Exception {
    var window = Fx.call(() -> {
      stage.setScene(new Scene(new javafx.scene.layout.Region()));
      var view = new WorkspaceView((_, _, _) -> {
        throw new java.io.IOException("No terminals here");
      }, app.tessilla.terminal.Appearance.defaults(), _ -> true, () -> {
      });
      var other = new Stage();
      other.setScene(themes.install(new Scene(view, 1100, 720)));
      other.show();
      view.openPage("Impostazioni", tabs, () -> {
      });
      return other;
    });
    try {
      for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
        run(() -> themes.set(theme));
        run(tabs::showPreferences);
        Fx.save(Fx.snapshot(Fx.call(() -> window.getScene().getRoot())), "settings-tab-" + theme);
        assertTrue(Fx.call(() -> tabs.getWidth() > 1000), "the page does not take the width of the window");
      }
    } finally {
      run(window::close);
    }
  }

  /**
   * Both tabs are in the same window, but Enter must only reach the one that is shown.
   */
  @Test
  void enterInThePreferencesDoesNotUnlockTheVault() throws Exception {
    run(() -> {
      tabs.showPreferences();
      tabs.applyCss();
      tabs.layout();
      ((TextField) credentials.lookup("#master-password")).setText(PASSWORD);
      var field = (TextField) tabs.lookup("#settings-font-size");
      field.requestFocus();
      input.send(field, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
    });
    // Unlocking clears the field at once, before it starts.
    assertEquals(PASSWORD, Fx.call(() -> ((TextField) credentials.lookup("#master-password")).getText()));
    assertEquals(Vault.State.LOCKED, vault.state());
  }

  private boolean passwordFocused() {
    try {
      return Fx.call(() -> stage.getScene().getFocusOwner() == credentials.lookup("#master-password"));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private String selected() throws Exception {
    return Fx.call(() -> tabs.getSelectionModel().getSelectedItem().getText());
  }
}
