package app.tessilla;

import app.tessilla.backup.Backup;
import app.tessilla.backup.BackupService;
import app.tessilla.files.LocalPrograms;
import app.tessilla.files.PartialFiles;
import app.tessilla.files.Places;
import app.tessilla.files.Scratch;
import app.tessilla.i18n.Language;
import app.tessilla.i18n.Texts;
import app.tessilla.mcp.*;
import app.tessilla.plugin.*;
import app.tessilla.plugin.api.AppWindow;
import app.tessilla.plugin.api.AssistantServer;
import app.tessilla.plugin.api.Dialogs;
import app.tessilla.profile.*;
import app.tessilla.settings.Command;
import app.tessilla.settings.Settings;
import app.tessilla.settings.SettingsStore;
import app.tessilla.settings.TerminalColors;
import app.tessilla.ssh.SshEnvironment;
import app.tessilla.ssh.SshKeys;
import app.tessilla.ssh.SshSession;
import app.tessilla.storage.DocumentsFolder;
import app.tessilla.storage.LastFolder;
import app.tessilla.storage.TextHistory;
import app.tessilla.storage.UserDirectories;
import app.tessilla.sync.CloudSync;
import app.tessilla.sync.SyncSettings;
import app.tessilla.sync.SyncStore;
import app.tessilla.terminal.Appearance;
import app.tessilla.terminal.LocalTerminal;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.terminal.UserPrompts;
import app.tessilla.ui.*;
import app.tessilla.updates.Releases;
import app.tessilla.vault.*;
import app.tessilla.workspace.LayoutLibrary;
import app.tessilla.workspace.LayoutStore;
import app.tessilla.workspace.SavedWorkspace;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.input.InputEvent;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import static app.tessilla.i18n.Texts.tr;

/**
 * Application entry point: creates the services and the main windows.
 */
public final class TessillaApp extends Application {

  private static final Logger LOG = LoggerFactory.getLogger(TessillaApp.class);
  private static final javafx.util.Duration SYNC_CHECK = javafx.util.Duration.seconds(2);
  private static final javafx.util.Duration LOCK_CHECK = javafx.util.Duration.seconds(5);
  /**
   * Distance between a window and the next one, which would otherwise hide it.
   */
  private static final double WINDOW_OFFSET = 30;
  private static final javafx.util.Duration LAYOUT_SAVE_DELAY = javafx.util.Duration.seconds(1);

  /**
   * Public, because with JavaFX on the module path the Java launcher starts a subclass of
   * Application by itself, without calling a main method that is not public: the language would
   * then never be chosen.
   */
  public static void main(String[] args) {
    UserDirectories.moveFromTessera();
    Texts.use(language());
    launch(TessillaApp.class, args);
  }

  /**
   * Read before everything else. If it cannot be, {@link #start} shows the problem.
   */
  private static Language language() {
    try {
      return new SettingsStore(SettingsStore.defaultFile()).load().language();
    } catch (IOException e) {
      LOG.warn("Could not read the language", e);
      return Language.SYSTEM;
    }
  }

  private final Vault vault = new Vault(Vault.defaultFile());
  private final QuickUnlock quickUnlock = new QuickUnlock(vault, new Fprintd(), QuickUnlock.defaultFile());
  private final SessionCatalog sessions = new SessionCatalog(LocalTerminal::openShell,
      () -> ProfileStore.open(ProfileStore.defaultFile()).hosts(), new RouteResolver(vault, quickUnlock),
      SshEnvironment.ofUser());
  private final LayoutStore layout = new LayoutStore(LayoutStore.defaultFile());
  private final PauseTransition saveLayout = new PauseTransition(LAYOUT_SAVE_DELAY);
  private final AutoLock autoLock =
      new AutoLock(vault, lockAfter(Settings.DEFAULT), InstantSource.system(), Platform::runLater);
  private final SettingsStore settingsStore = new SettingsStore(SettingsStore.defaultFile());
  private final Themes themes = new Themes();
  private Settings settings = Settings.defaults();
  /**
   * Color schemes of the hosts that have their own, by the key of their sessions.
   */
  private Map<String, TerminalColors> schemes = Map.of();
  private final CloudSync cloudSync =
      new CloudSync(SyncStore.ofUser(), vault, new AppData(), Platform::runLater);
  /**
   * The tab of the settings, in the window where it was opened, or null.
   */
  private WorkspaceView.Page settingsPage;
  private MainWindow settingsHost;
  private final CollapsedGroups collapsedGroups = new CollapsedGroups(CollapsedGroups.defaultFile());
  private final HostShortcuts hostShortcuts = HostShortcuts.ofUser();
  private Stage hostsWindow;
  private Stage layoutsWindow;
  private final LayoutLibrary layoutLibrary = new LayoutLibrary(LayoutLibrary.defaultFile());
  /**
   * Content of the hosts window and its data, while it is open.
   */
  private HostsPane hostsPane;
  private ProfileStore hostsStore;
  /**
   * Content of the settings window, while it is open.
   */
  private SettingsTabs settingsTabs;
  private SettingsPane preferencesPane;
  private ColorsPane colorsPane;
  private EditorsPane editorsPane;
  private CloudPane cloudPane;
  private final List<MainWindow> mainWindows = new ArrayList<>();
  private final LastFolder lastFolder = new LastFolder(LastFolder.defaultFile());
  private final FileTools fileTools = new FileTools(
      new WindowFileDialogs(() -> current().stage(), themes, lastFolder),
      new PartialFiles(PartialFiles.defaultFile()), new Places(Places.defaultFile()),
      new Scratch(Scratch.defaultFolder()), LocalPrograms.installed(), ProgramLauncher.SYSTEM,
      () -> showEditors(current().stage()));
  private final Windows windows = new OpenWindows();
  /**
   * What an assistant can do with the tabs and the terminals that the user sees.
   */
  private final AssistantTerminals terminals = new AssistantTerminals(
      () -> mainWindows.stream().map(MainWindow::workspace).toList(),
      () -> current().workspace(), view -> windows.show(view));
  /**
   * Window used last, where hosts are opened.
   */
  private MainWindow lastUsed;
  /**
   * While quitting, closing the windows one by one must not change the saved layout.
   */
  private boolean quitting;
  /**
   * The newer version published on GitHub, once known, until the user hides it.
   */
  private Releases.Release newVersion;
  /**
   * Lets assistants like Claude use Tessilla.
   */
  private final McpService assistants = new McpService(McpSettings.defaultFile(),
      new McpActivity(McpActivity.defaultFile()), new AssistantBackend(),
      AppVersion.current());
  /**
   * Asks for the command to run in the terminals of a tab, with the ones run before.
   */
  private final CommandDialog commands = new CommandDialog(
      () -> current().stage(), themes::install, TextHistory.forCommands());
  /**
   * The plugins, started before the windows open.
   */
  private PluginHost plugins;

  @Override
  public void start(Stage stage) {
    // After everything else, also when the desktop session ends.
    Runtime.getRuntime().addShutdownHook(new Thread(fileTools.scratch()::close, "scratch"));
    startAutomaticLock();
    startSynchronization();
    // Before the settings, which have the shortcuts of their commands.
    startPlugins();
    var settingsProblem = loadSettings();
    themes.set(settings.theme());
    themes.setColors(settings.colors());
    fileTools.transfers().set(settings.transfers());
    fileTools.editors().set(settings.editors());
    autoLock.setLimit(lockAfter(settings));
    openLayout(stage);
    saveLayout.setOnFinished(_ -> saveLayout());
    mainWindows.forEach(window -> window.workspace().setOnChange(saveLayout::playFromStart));
    assistants.start();
    checkNewVersion();
    LOG.info("Tessilla started");
    settingsProblem.ifPresent(problem -> showError(stage, tr("app.settingsUnreadable"),
        tr("app.settingsUnreadableDetails", problem)));
    if (AotTraining.requested()) {
      startAotTraining();
    }
  }

  /**
   * Only while the packages are built, to make their AOT cache: see {@link AotTraining}.
   */
  private void startAotTraining() {
    AotTraining.start(new AotTraining.App() {
      @Override
      public WorkspaceView current() {
        return TessillaApp.this.current().workspace();
      }

      @Override
      public AssistantTerminals terminals() {
        return terminals;
      }
    });
  }

  /**
   * Starts the plugins. With {@code --safe-mode} only the built-in ones start; and also when the list
   * of the disabled ones cannot be read, because the user may have turned off one that does not work.
   */
  private void startPlugins() {
    boolean safeMode = getParameters().getRaw().contains("--safe-mode");
    var disabled = PluginSettings.DEFAULT.disabled();
    try {
      disabled = PluginSettings.load(PluginSettings.defaultFile()).disabled();
    } catch (IOException e) {
      LOG.warn("Could not read the settings of the plugins: only the built-in ones start", e);
      safeMode = true;
    }
    plugins = new PluginHost(PluginLoader.ofUser(), disabled, safeMode, new PluginServices());
    plugins.start();
  }

  // --- Main windows ---

  private MainWindow openWindow(Stage stage) {
    var workspace = new WorkspaceView(sessions.local(), Appearance.defaults(),
        question -> !settings.confirmClose() || confirm(stage, question, tr("common.close")),
        stage::close);
    var pluginWindow = new PluginWindow(stage, workspace);
    workspace.setFileTools(fileTools);
    workspace.setTextPrompt(commands::ask);
    workspace.setWindows(windows);
    workspace.setDesktopNotice((title, text) -> {
      if (settings.desktopNotices()) {
        DesktopNotices.show(title, text);
      }
    });
    workspace.addMenuButton(FontAwesomeSolid.PLUG, tr("connectionsMenu.open"),
        connections(workspace)::items);
    workspace.addMenuButton(FontAwesomeSolid.TH_LARGE, tr("layoutsMenu.open"), layouts(stage, workspace)::items);
    workspace.addIconCommand(Command.HOSTS, FontAwesomeSolid.SERVER, this::showHosts);
    var lock = workspace.addIconCommand(Command.LOCK_VAULT, FontAwesomeSolid.LOCK_OPEN, vault::lock);
    addPluginCommands(workspace, pluginWindow);
    workspace.addIconCommand(Command.SETTINGS, "⋮", () -> showPreferences(current().stage()));
    workspace.addShortcut(Command.CREDENTIALS, () -> showCredentials(current().stage()));
    workspace.addShortcut(Command.NEW_WINDOW, () -> windows.open().newTab());
    workspace.addShortcut(Command.QUIT, this::quit);
    workspace.apply(settings);
    workspace.setSchemes(schemes);
    showNewVersion(workspace);
    showVault(workspace, lock, vault.state() == Vault.State.UNLOCKED);
    var vaultChanges = vault.onChange(() -> {
      boolean unlocked = vault.state() == Vault.State.UNLOCKED;
      Platform.runLater(() -> showVault(workspace, lock, unlocked));
    });

    if (!mainWindows.isEmpty()) {
      var previous = mainWindows.getLast().stage();
      stage.setX(previous.getX() + WINDOW_OFFSET);
      stage.setY(previous.getY() + WINDOW_OFFSET);
    }
    var window = new MainWindow(stage, workspace, vaultChanges, pluginWindow);
    mainWindows.add(window);
    lastUsed = window;
    prepare(stage);
    stage.setTitle("Tessilla");
    if (!settings.nativeWindow()) {
      // Only before the window is shown: those already open keep their title bar.
      stage.initStyle(StageStyle.EXTENDED);
      workspace.placeTabsInTitleBar();
    }
    stage.setScene(themes.install(new Scene(workspace, 1100, 720)));
    stage.focusedProperty().subscribe(focused -> {
      if (focused) {
        lastUsed = window;
      }
    });
    stage.setOnCloseRequest(event -> {
      if (!workspace.confirmClose()) {
        event.consume();
      }
    });
    stage.setOnHidden(_ -> closed(window));
    stage.show();
    return window;
  }

  /**
   * Asks GitHub, in the background, whether a newer version is out. Without the network, or if
   * GitHub does not answer, nothing is said: the next start will ask again.
   */
  private void checkNewVersion() {
    if (!settings.checkUpdates()) {
      return;
    }
    Thread.ofVirtual().name("tessilla-releases").start(() -> {
      try (var client = Releases.client()) {
        Releases.newerThan(AppVersion.current(), client, Releases.LATEST).ifPresent(release ->
            Platform.runLater(() -> {
              newVersion = release;
              LOG.info("Tessilla {} is out", release.version());
              mainWindows.forEach(window -> showNewVersion(window.workspace()));
            }));
      } catch (IOException e) {
        LOG.info("Could not check for a new version: {}", e.getMessage());
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      }
    });
  }

  private void showNewVersion(WorkspaceView workspace) {
    if (newVersion != null) {
      workspace.showNewVersion(newVersion.version(), newVersion.page(), () -> {
        newVersion = null;
        mainWindows.forEach(window -> window.workspace().hideNewVersion());
      });
    }
  }

  /**
   * The saved arrangements of tabs beside the tabs, which open in this window.
   */
  private LayoutsMenu layouts(Stage stage, WorkspaceView workspace) {
    return new LayoutsMenu(layoutLibrary, workspace::save, saved -> openLayout(stage, workspace, saved),
        (suggested, tabs) -> LayoutsMenu.askName(stage, themes::install, tr("layoutsMenu.saveTitle"),
            suggested, tabs),
        name -> confirm(stage, tr("layoutsMenu.replace", name), tr("layoutsMenu.replaceAction")),
        this::showLayouts,
        problem -> showError(stage, tr("layoutsMenu.problem"), problem));
  }

  /**
   * Adds the tabs of a saved arrangement to a window, opening every connection again.
   */
  private void openLayout(Stage stage, WorkspaceView workspace, SavedWorkspace saved) {
    try {
      var restorer = sessions.restorer(sessions::hosts);
      workspace.restore(saved, key -> restore(key, restorer));
      stage.toFront();
    } catch (IllegalArgumentException e) {
      LOG.warn("A saved layout is not valid: {}", e.getMessage());
      showError(stage, tr("layoutsMenu.problem"), e.getMessage());
    }
  }

  private void showLayouts() {
    if (layoutsWindow != null) {
      layoutsWindow.toFront();
      layoutsWindow.requestFocus();
      return;
    }
    var owner = current().stage();
    var window = new Stage();
    layoutsWindow = window;
    var pane = new LayoutsPane(layoutLibrary,
        saved -> openLayout(current().stage(), current().workspace(), saved),
        name -> confirm(window, tr("layoutsPane.delete", name), tr("common.delete")),
        window::close);
    // Also arrangements saved from the menu while it is open.
    window.focusedProperty().subscribe(focused -> {
      if (focused) {
        pane.reload();
      }
    });
    window.initOwner(owner);
    window.setTitle(tr("layoutsPane.title"));
    window.setScene(themes.install(new Scene(pane, 520, 460)));
    window.setOnHidden(_ -> layoutsWindow = null);
    prepare(window);
    window.show();
  }

  /**
   * The saved hosts beside the tabs, which connect in this window without opening the list.
   */
  private ConnectionsMenu connections(WorkspaceView workspace) {
    return new ConnectionsMenu(sessions::hosts, hostShortcuts,
        profile -> workspace.openTab(sessions.saved(profile)), this::showHosts,
        problem -> showError(current().stage(), tr("app.hostsUnreadable"),
            tr("app.fileUnchanged", problem)));
  }

  /**
   * An open padlock locks the vault; a closed one, which cannot be used, says that it already is.
   */
  private static void showVault(WorkspaceView workspace, Button lock, boolean unlocked) {
    lock.setDisable(!unlocked);
    workspace.setCommandIcon(Command.LOCK_VAULT,
        unlocked ? FontAwesomeSolid.LOCK_OPEN : FontAwesomeSolid.LOCK);
  }

  /**
   * The other windows stay open, so only the last one to close keeps its place in the layout.
   */
  private void closed(MainWindow window) {
    boolean last = mainWindows.size() == 1;
    if (last && !quitting) {
      saveLayout.stop();
      saveLayout();
    }
    mainWindows.remove(window);
    if (lastUsed == window && !last) {
      lastUsed = mainWindows.getLast();
    }
    window.vaultChanges().close();
    window.workspace().close();
    window.plugins().closed();
    if (last) {
      assistants.close();
      plugins.stop();
      if (activityWindow != null) {
        activityWindow.close();
      }
      layout.close();
      cloudSync.close();
      vault.lock();
      // The key kept for the finger lasts only while a window is open.
      vault.forgetQuickUnlock();
    } else if (!quitting) {
      saveLayout.playFromStart();
    }
  }

  private MainWindow current() {
    return lastUsed;
  }

  /**
   * Closes every window, asking once. Unlike closing them one by one, all of them will open again.
   */
  private void quit() {
    long busy = mainWindows.stream().mapToLong(window -> window.workspace().countBusy()).sum();
    if (busy > 0 && settings.confirmClose()
        && !confirm(current().stage(), tr("app.confirmQuit", busy), tr("common.close"))) {
      return;
    }
    saveLayout.stop();
    saveLayout();
    quitting = true;
    List.copyOf(mainWindows).forEach(window -> window.stage().close());
  }

  private final class OpenWindows implements Windows {

    @Override
    public List<Destination> others(WorkspaceView current) {
      return mainWindows.stream().map(MainWindow::workspace)
          .filter(workspace -> workspace != current)
          .map(workspace -> new Destination(workspace.title(), workspace))
          .toList();
    }

    @Override
    public WorkspaceView open() {
      var window = openWindow(new Stage());
      window.workspace().setOnChange(saveLayout::playFromStart);
      return window.workspace();
    }

    @Override
    public void show(WorkspaceView workspace) {
      mainWindows.stream().filter(window -> window.workspace() == workspace).findFirst().ifPresent(window -> {
        lastUsed = window;
        window.stage().toFront();
        window.stage().requestFocus();
      });
    }
  }

  // --- Shared windows ---

  private void showHosts() {
    var owner = current().stage();
    if (hostsWindow != null) {
      hostsWindow.toFront();
      hostsWindow.requestFocus();
      return;
    }
    ProfileStore store;
    try {
      // Opened every time, so that a file fixed by hand works without a restart.
      store = openHosts();
    } catch (IOException e) {
      LOG.warn("Could not read the hosts", e);
      showError(owner, tr("app.hostsUnreadable"),
          tr("app.fileUnchanged", e.getMessage()));
      return;
    }
    var window = new Stage();
    hostsWindow = window;
    var hosts = new HostsPane(store, collapsedGroups, hostShortcuts, System.getProperty("user.name"),
        current -> chooseKey(window, current),
        () -> chooseTabbyFile(window), vault, UserDirectories.home(),
        () -> showCredentials(owner), () -> settings.colors().custom(),
        (question, action) -> confirm(window, question, action),
        profiles -> connect(target -> target.openTabs(profiles.stream().map(sessions::saved).toList())),
        profile -> connect(target -> target.openFiles(sessions.saved(profile))),
        host -> connect(target -> target.openTab(sessions.quick(host))));
    window.initOwner(owner);
    window.setTitle(tr("app.hostsTitle"));
    window.setScene(themes.install(new Scene(hosts, 620, 560)));
    hostsPane = hosts;
    hostsStore = store;
    window.setOnHidden(_ -> {
      hostsWindow = null;
      hostsPane = null;
      hostsStore = null;
    });
    prepare(window);
    window.show();
  }

  /**
   * Opens the saved hosts. Their colors are applied now, and after each change.
   */
  private ProfileStore openHosts() throws IOException {
    var store = ProfileStore.open(ProfileStore.defaultFile());
    store.setOnChange(() -> applySchemes(store.hosts()));
    applySchemes(store.hosts());
    return store;
  }

  private void applySchemes(List<HostProfile> hosts) {
    schemes = schemesOf(hosts);
    mainWindows.forEach(open -> open.workspace().setSchemes(schemes));
  }

  /**
   * The colors of the hosts by the keys of their sessions. A terminal opened by address, as with a
   * quick connection or by an assistant, gets the colors of the saved host with the same user,
   * address and port, if only one has colors there.
   */
  static Map<String, TerminalColors> schemesOf(List<HostProfile> hosts) {
    var schemes = new HashMap<String, TerminalColors>();
    var byAddress = new HashMap<String, List<TerminalColors>>();
    for (var host : hosts) {
      if (host.colors() != null) {
        schemes.put(SessionCatalog.keyOf(host), host.colors());
        if (host.jump() == null) {
          byAddress.computeIfAbsent(SessionCatalog.quickKeyOf(host.user(), host.host(), host.port()),
              _ -> new ArrayList<>()).add(host.colors());
        }
      }
    }
    byAddress.forEach((key, colors) -> {
      if (colors.stream().distinct().count() == 1) {
        schemes.put(key, colors.getFirst());
      }
    });
    return Map.copyOf(schemes);
  }

  /**
   * Without the hosts, their terminals use the general scheme. The window of the hosts shows the problem.
   */
  private List<HostProfile> startupHosts() {
    try {
      return sessions.hosts();
    } catch (IOException e) {
      LOG.warn("Could not read the hosts", e);
      return List.of();
    }
  }

  private void showPreferences(Stage owner) {
    openSettings(owner);
    settingsTabs.showPreferences();
  }

  private void showEditors(Stage owner) {
    openSettings(owner);
    settingsTabs.showEditors();
  }

  private void showCredentials(Stage owner) {
    openSettings(owner);
    settingsTabs.showCredentials();
  }

  /**
   * Shows the settings in a tab of the window, or where they are already open.
   */
  private void openSettings(Stage owner) {
    if (settingsPage != null && settingsPage.isOpen()) {
      windows.show(settingsHost.workspace());
      settingsPage.show();
      return;
    }
    var host = mainWindows.stream().filter(open -> open.stage() == owner).findFirst().orElse(current());
    // The dialogs of the settings belong to the window of their tab.
    var window = host.stage();
    var page = new AtomicReference<WorkspaceView.Page>();
    var fonts = Appearance.fixedWidthFonts();
    var preferences = new SettingsPane(settings, fonts,
        // This form does not include the colors, which may have changed while it was open.
        edited -> applySettings(edited.withColors(settings.colors()).withEditors(settings.editors())),
        () -> page.get().close());
    var colors = new ColorsPane(settings.colors(),
        owner.getScene().getPreferences().getColorScheme() == ColorScheme.DARK,
        changed -> applySettings(settings.withColors(changed)),
        question -> confirm(window, question, tr("common.delete")));
    var editors = new EditorsPane(settings.editors(), fonts,
        changed -> applySettings(settings.withEditors(changed)));
    var credentials = new CredentialsPane(vault, quickUnlock,
        id -> ProfileStore.open(ProfileStore.defaultFile()).usersOf(id),
        System.getProperty("user.name"), current -> chooseKey(window, current),
        question -> confirm(window, question, tr("common.delete")), new KeyInstaller(window));
    var backup = new BackupPane(new BackupService(new AppData(), vault), vault,
        name -> chooseBackupTarget(window, name), () -> chooseBackup(window));
    var cloud = new CloudPane(cloudSync, vault, () -> showCredentials(owner),
        (question, action) -> confirm(window, question, action),
        () -> UnlockDialog.ask(window, themes::install, vault, tr("cloudPane.unlockHelp")));
    var assistantsPane = new McpPane(assistants, (question, action) -> confirm(window, question, action),
        () -> activityWindow().show(window));
    preferencesPane = preferences;
    colorsPane = colors;
    editorsPane = editors;
    cloudPane = cloud;
    settingsTabs = new SettingsTabs(preferences, colors, editors, credentials, backup, cloud);
    settingsTabs.addAssistants(assistantsPane);
    settingsTabs.addPlugins(new PluginsPane(plugins.plugins(), pluginManager(), () -> choosePlugin(window),
        (question, action) -> confirm(window, question, action)));
    var pluginPages = pluginPages();
    pluginPages.forEach(settingsTabs::addPage);
    settingsHost = host;
    settingsPage = host.workspace().openPage(tr("app.settingsTitle"), settingsTabs, () -> {
      credentials.close();
      backup.close();
      cloud.close();
      assistantsPane.close();
      pluginPages.values().forEach(TessillaApp::closePage);
      settingsPage = null;
      settingsHost = null;
      settingsTabs = null;
      preferencesPane = null;
      colorsPane = null;
      editorsPane = null;
      cloudPane = null;
    });
    page.set(settingsPage);
  }

  private void applySettings(Settings changed) throws IOException {
    settingsStore.save(changed);
    settings = changed;
    themes.set(settings.theme());
    themes.setColors(settings.colors());
    fileTools.transfers().set(settings.transfers());
    fileTools.editors().set(settings.editors());
    mainWindows.forEach(open -> open.workspace().apply(settings));
    autoLock.setLimit(lockAfter(settings));
    saveLayout();
  }

  /**
   * Keeps the open windows up to date, or they would save the old data again.
   */
  private final class AppData implements BackupService.Data, CloudSync.Data {

    @Override
    public Settings settings() throws IOException {
      return settingsStore.load();
    }

    @Override
    public void apply(Settings imported) throws IOException {
      applySettings(imported);
      // The settings window may have been closed, or opened again, during the import.
      if (preferencesPane != null) {
        preferencesPane.load(imported);
        colorsPane.show(imported.colors());
        editorsPane.load(imported.editors());
      }
    }

    @Override
    public boolean isEditing() {
      return preferencesPane != null && (preferencesPane.isEditing() || colorsPane.isEditing()
          || editorsPane.isEditing());
    }

    @Override
    public ProfileStore hosts() throws IOException {
      return hostsStore != null ? hostsStore : openHosts();
    }

    @Override
    public void hostsChanged() {
      if (hostsPane != null) {
        hostsPane.reload();
      }
    }

    @Override
    public Optional<SyncSettings> sync() throws IOException {
      return cloudSync.saved();
    }

    @Override
    public void applySync(SyncSettings imported) throws IOException {
      cloudSync.configure(imported);
      if (cloudPane != null) {
        cloudPane.reload();
      }
    }
  }

  private ActivityWindow activityWindow;

  /**
   * A saved tab whose kind is not known, like one of a plugin that is not loaded, keeps its place.
   */
  private TerminalSession.Factory restore(String key, Function<String, TerminalSession.Factory> restorer) {
    var program = plugins.extensions().restorer(key);
    if (program.isPresent()) {
      return ProgramSessions.of(program.get().get());
    }
    var store = plugins.extensions().storeRestorer(key);
    if (store.isPresent()) {
      try {
        return StoreSessions.of(store.get().apply(key));
      } catch (RuntimeException e) {
        LOG.warn("A plugin could not open the files of a saved tab again", e);
        return StoreSessions.unavailable(key, e.getMessage() == null ? tr("plugins.sessionUnavailable")
            : e.getMessage());
      }
    }
    try {
      return restorer.apply(key);
    } catch (IllegalArgumentException e) {
      LOG.warn("A saved tab cannot be opened again: {}", e.getMessage());
      return ProgramSessions.unavailable(key);
    }
  }

  private ActivityWindow activityWindow() {
    if (activityWindow == null) {
      activityWindow = new ActivityWindow(assistants.activity(), themes::install);
    }
    return activityWindow;
  }

  // --- Plugins ---

  /**
   * The buttons of the commands of plugins, before that of the settings, and their shortcuts.
   */
  private void addPluginCommands(WorkspaceView workspace, PluginWindow window) {
    for (var entry : plugins.extensions().commands()) {
      Runnable action = () -> {
        try {
          entry.action().accept(window);
        } catch (RuntimeException e) {
          LOG.warn("The command {} of a plugin failed", entry.command(), e);
        }
      };
      plugins.extensions().button(entry.command()).ifPresentOrElse(
          symbol -> workspace.addIconCommand(entry.command(), symbol, action),
          () -> workspace.addShortcut(entry.command(), action));
    }
  }

  /**
   * Null if the list of the plugins turned off cannot be read.
   */
  private PluginManager pluginManager() {
    try {
      return new PluginManager(PluginSettings.defaultFile(), PluginLoader.defaultFolder(), plugins.plugins());
    } catch (IOException e) {
      LOG.warn("Could not read the settings of the plugins", e);
      return null;
    }
  }

  private Optional<Path> choosePlugin(Stage owner) {
    var chooser = new FileChooser();
    chooser.setTitle(tr("pluginsPane.chooseJar"));
    chooser.getExtensionFilters().addAll(
        new FileChooser.ExtensionFilter(tr("pluginsPane.jarFilter"), "*.jar"),
        new FileChooser.ExtensionFilter(tr("app.allFiles"), "*"));
    return openWithLastFolder(chooser, owner);
  }

  /**
   * The pages of the plugins for the settings window, by title; one that fails is left out.
   */
  private Map<String, Node> pluginPages() {
    var pages = new LinkedHashMap<String, Node>();
    for (var page : plugins.extensions().pages()) {
      try {
        pages.put(page.title(), page.page().get());
      } catch (RuntimeException e) {
        LOG.warn("A plugin could not create its page of the settings", e);
      }
    }
    return pages;
  }

  private static void closePage(Node page) {
    if (page instanceof AutoCloseable closeable) {
      try {
        closeable.close();
      } catch (Exception e) {
        LOG.warn("A plugin could not close its page of the settings", e);
      }
    }
  }

  /**
   * What every plugin receives from the application.
   */
  private final class PluginServices implements AppServices {

    private final app.tessilla.plugin.api.Windows windows = new app.tessilla.plugin.api.Windows() {
      @Override
      public List<AppWindow> all() {
        return mainWindows.stream().<AppWindow>map(MainWindow::plugins).toList();
      }

      @Override
      public Optional<AppWindow> current() {
        return Optional.ofNullable(lastUsed).map(MainWindow::plugins);
      }
    };

    private final Dialogs dialogs = new Dialogs() {
      @Override
      public boolean confirm(Window owner, String question, String action) {
        return TessillaApp.this.confirm(owner, question, action);
      }

      @Override
      public void showError(Window owner, String header, String details) {
        TessillaApp.this.showError(owner, header, details);
      }

      @Override
      public Scene style(Scene scene) {
        return themes.install(scene);
      }
    };

    @Override
    public app.tessilla.plugin.api.Windows windows() {
      return windows;
    }

    @Override
    public Dialogs dialogs() {
      return dialogs;
    }

    @Override
    public AssistantServer assistants() {
      return assistantServer;
    }

    private final AssistantServer assistantServer = new AssistantServer() {
      @Override
      public Optional<Server> running() {
        return assistants.running();
      }

      @Override
      public boolean enabled() {
        return assistants.settings().enabled();
      }

      @Override
      public void enable() throws IOException {
        assistants.apply(assistants.settings().withEnabled(true));
      }

      @Override
      public String model() {
        return assistants.settings().model();
      }

      @Override
      public String effort() {
        return assistants.settings().effort();
      }

      @Override
      public String problem() {
        return assistants.problem();
      }

      @Override
      public void showActivity() {
        activityWindow().show(current().stage());
      }

      @Override
      public Optional<String> hostName(String id) {
        return TessillaApp.this.hostName(id);
      }
    };
  }

  /**
   * The name of the saved host with this id, which is what assistants pass to the tools.
   */
  private Optional<String> hostName(String id) {
    try {
      var wanted = UUID.fromString(id);
      return sessions.hosts().stream().filter(host -> host.id().equals(wanted))
          .map(HostProfile::name).findFirst();
    } catch (IllegalArgumentException | IOException _) {
      return Optional.empty();
    }
  }

  /**
   * Makes keys on this computer, and installs them with the same hosts and connections as the terminals.
   */
  private final class KeyInstaller implements CredentialsPane.KeyTools {

    private final UserPrompts prompts;

    private KeyInstaller(Stage window) {
      prompts = new WindowPrompts(() -> window, themes::install, "");
    }

    @Override
    public String suggestedFile() {
      return SshKeys.suggestedFile(UserDirectories.home());
    }

    @Override
    public void generate(Path file, Secret passphrase) throws IOException {
      String computer;
      try {
        computer = InetAddress.getLocalHost().getHostName();
      } catch (IOException _) {
        computer = "tessilla";
      }
      // As ssh-keygen does, so that the servers show whose key it is.
      SshKeys.generate(file, passphrase, System.getProperty("user.name") + "@" + computer);
    }

    @Override
    public List<HostProfile> hosts() throws IOException {
      return sessions.hosts();
    }

    @Override
    public boolean install(UUID host, Credential.KeyCredential key) throws IOException {
      var publicKey = SshKeys.publicKey(SshKeys.file(key.keyFile()), key.passphrase());
      try (var session = SshSession.open(sessions.setup(host, prompts), sessions.environment(), prompts)) {
        return SshKeys.install(session, publicKey);
      }
    }

    @Override
    public void use(UUID host, UUID credential) throws IOException {
      var store = hostsStore != null ? hostsStore : openHosts();
      var profile = store.find(host).orElseThrow(() -> new IOException(tr("sessionCatalog.notSaved")));
      store.save(profile.withCredential(credential));
      if (hostsPane != null) {
        hostsPane.reload();
      }
    }
  }

  /**
   * What assistants use: the same hosts, vault and connections as the terminals.
   */
  private final class AssistantBackend implements TessillaTools.Backend {

    private final UserPrompts prompts = new WindowPrompts(
        () -> current() == null ? null : current().stage(), themes::install, tr("mcp.promptPrefix"));

    @Override
    public SessionCatalog sessions() {
      return sessions;
    }

    @Override
    public UserPrompts prompts() {
      return prompts;
    }

    @Override
    public boolean confirmConnections() {
      return assistants.settings().confirmConnections();
    }

    @Override
    public TerminalTools.Workspaces workspaces() {
      return terminals;
    }
  }

  /**
   * Opens the windows of the previous session, or a window with a new tab.
   */
  private void openLayout(Stage first) {
    var hosts = startupHosts();
    applySchemes(hosts);
    var restorer = sessions.restorer(() -> hosts);
    var saved = settings.restoreLayout() ? layout.load() : List.<SavedWorkspace>of();
    var stage = first;
    for (var window : saved) {
      if (window.tabs() == null || window.tabs().isEmpty()) {
        continue;
      }
      var workspace = openWindow(stage).workspace();
      try {
        workspace.restore(window, key -> restore(key, restorer));
      } catch (IllegalArgumentException e) {
        LOG.warn("A saved window is not valid: {}", e.getMessage());
        workspace.newTab();
      }
      stage = new Stage();
    }
    if (mainWindows.isEmpty()) {
      openWindow(first).workspace().newTab();
    }
  }

  private void saveLayout() {
    if (settings.restoreLayout()) {
      layout.save(mainWindows.stream().map(window -> window.workspace().save())
          .filter(window -> !window.tabs().isEmpty()).toList());
    } else {
      layout.clear();
    }
  }

  /**
   * Returns what went wrong, if the default settings must be used.
   */
  private Optional<String> loadSettings() {
    try {
      settings = settingsStore.load();
      return Optional.empty();
    } catch (IOException e) {
      LOG.warn("Could not read the settings", e);
      return Optional.of(e.getMessage());
    }
  }

  private static Duration lockAfter(Settings settings) {
    return Duration.ofMinutes(settings.lockMinutes());
  }

  private void showError(Window owner, String header, String text) {
    var alert = new Alert(Alert.AlertType.ERROR, text);
    alert.initOwner(owner);
    themes.install(alert.getDialogPane().getScene());
    alert.setTitle("Tessilla");
    alert.setHeaderText(header);
    alert.showAndWait();
  }

  /**
   * Gives a window its icon, and counts what the user does in it as use of Tessilla.
   */
  private void prepare(Stage window) {
    AppIcon.apply(window);
    window.addEventFilter(InputEvent.ANY, _ -> autoLock.touch());
  }

  /**
   * Locks the vault when Tessilla is not used. Open SSH sessions are not affected.
   */
  private void startAutomaticLock() {
    var check = new Timeline(new KeyFrame(LOCK_CHECK, _ -> {
      if (autoLock.check()) {
        LOG.info("Vault locked after {} minutes without use", settings.lockMinutes());
      }
    }));
    check.setCycleCount(Animation.INDEFINITE);
    check.play();
  }

  private void startSynchronization() {
    var check = new Timeline(new KeyFrame(SYNC_CHECK, _ -> cloudSync.tick(Duration.ofNanos(System.nanoTime()))));
    check.setCycleCount(Animation.INDEFINITE);
    check.play();
  }

  /**
   * Opens hosts in the main window used last, which may not be the one that opened the list.
   */
  private void connect(Consumer<WorkspaceView> open) {
    // Closing the list can give the focus to another main window.
    var target = current().workspace();
    hostsWindow.close();
    windows.show(target);
    open.accept(target);
  }

  private Optional<Path> chooseTabbyFile(Stage owner) {
    var chooser = new FileChooser();
    chooser.setTitle(tr("app.chooseTabby"));
    chooser.getExtensionFilters().addAll(
        new FileChooser.ExtensionFilter(tr("app.tabbyFilter"), "*.yaml", "*.yml"),
        new FileChooser.ExtensionFilter(tr("app.allFiles"), "*"));
    return openWithLastFolder(chooser, owner);
  }

  private Optional<Path> chooseBackupTarget(Stage owner, String name) {
    var chooser = backupChooser(tr("app.exportTitle"));
    chooser.setInitialDirectory(lastFolder.last().orElseGet(
        () -> DocumentsFolder.find(System.getenv(), UserDirectories.home())).toFile());
    chooser.setInitialFileName(name);
    var chosen = Optional.ofNullable(chooser.showSaveDialog(owner)).map(File::toPath);
    chosen.ifPresent(lastFolder::rememberFile);
    return chosen;
  }

  private Optional<Path> chooseBackup(Stage owner) {
    return openWithLastFolder(backupChooser(tr("app.chooseBackup")), owner);
  }

  /**
   * Opens the dialog in the last folder used, and remembers the folder of the chosen file.
   */
  private Optional<Path> openWithLastFolder(FileChooser chooser, Stage owner) {
    lastFolder.last().ifPresent(folder -> chooser.setInitialDirectory(folder.toFile()));
    var chosen = Optional.ofNullable(chooser.showOpenDialog(owner)).map(File::toPath);
    chosen.ifPresent(lastFolder::rememberFile);
    return chosen;
  }

  private static FileChooser backupChooser(String title) {
    var chooser = new FileChooser();
    chooser.setTitle(title);
    chooser.getExtensionFilters().addAll(
        new FileChooser.ExtensionFilter(tr("app.backupFilter"),
            "*" + Backup.EXTENSION, "*" + Backup.OLD_EXTENSION),
        new FileChooser.ExtensionFilter(tr("app.allFiles"), "*"));
    return chooser;
  }

  private static Optional<Path> chooseKey(Stage owner, String current) {
    var chooser = new FileChooser();
    chooser.setTitle(tr("app.chooseKey"));
    KeyFolder.of(current, UserDirectories.home())
        .ifPresent(folder -> chooser.setInitialDirectory(folder.toFile()));
    return Optional.ofNullable(chooser.showOpenDialog(owner)).map(File::toPath);
  }

  private boolean confirm(Window owner, String question, String action) {
    var proceed = new ButtonType(action, ButtonBar.ButtonData.OK_DONE);
    var keep = new ButtonType(tr("common.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
    var alert = new Alert(Alert.AlertType.CONFIRMATION, question, proceed, keep);
    alert.initOwner(owner);
    themes.install(alert.getDialogPane().getScene());
    alert.setTitle("Tessilla");
    alert.setHeaderText(null);
    // Enter must not confirm by accident.
    ((Button) alert.getDialogPane().lookupButton(proceed)).setDefaultButton(false);
    ((Button) alert.getDialogPane().lookupButton(keep)).setDefaultButton(true);
    return alert.showAndWait().filter(proceed::equals).isPresent();
  }
}
