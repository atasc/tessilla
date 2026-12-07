package app.tessera;

import app.tessera.backup.Backup;
import app.tessera.backup.BackupService;
import app.tessera.i18n.Language;
import app.tessera.i18n.Texts;
import app.tessera.profile.KeyFolder;
import app.tessera.files.LocalPrograms;
import app.tessera.files.PartialFiles;
import app.tessera.files.Places;
import app.tessera.files.Scratch;
import app.tessera.mcp.ClaudeCode;
import app.tessera.mcp.McpActivity;
import app.tessera.mcp.McpService;
import app.tessera.mcp.McpSettings;
import app.tessera.mcp.TesseraTools;
import app.tessera.profile.CollapsedGroups;
import app.tessera.profile.HostProfile;
import app.tessera.profile.HostShortcuts;
import app.tessera.profile.ProfileStore;
import app.tessera.profile.RouteResolver;
import app.tessera.profile.SessionCatalog;
import app.tessera.storage.UserDirectories;
import app.tessera.terminal.TerminalSession;
import app.tessera.terminal.UserPrompts;
import app.tessera.settings.Command;
import app.tessera.settings.Settings;
import app.tessera.settings.SettingsStore;
import app.tessera.settings.TerminalColors;
import app.tessera.ssh.SshEnvironment;
import app.tessera.storage.DocumentsFolder;
import app.tessera.storage.LastFolder;
import app.tessera.storage.TextHistory;
import app.tessera.sync.CloudSync;
import app.tessera.sync.SyncStore;
import app.tessera.terminal.Appearance;
import app.tessera.terminal.LocalTerminal;
import app.tessera.ui.AppIcon;
import app.tessera.ui.AppVersion;
import app.tessera.ui.BackupPane;
import app.tessera.ui.CloudPane;
import app.tessera.ui.CommandDialog;
import app.tessera.ui.ColorsPane;
import app.tessera.ui.ConnectionsMenu;
import app.tessera.ui.CredentialsPane;
import app.tessera.ui.EditorsPane;
import app.tessera.ui.FileTools;
import app.tessera.ui.HostsPane;
import app.tessera.mcp.TerminalTools;
import app.tessera.plugin.AppServices;
import app.tessera.plugin.PluginHost;
import app.tessera.plugin.PluginLoader;
import app.tessera.plugin.PluginSettings;
import app.tessera.plugin.ProgramSessions;
import app.tessera.plugin.api.AppWindow;
import app.tessera.plugin.api.Dialogs;
import app.tessera.ui.ActivityWindow;
import app.tessera.ui.AssistantTerminals;
import app.tessera.ui.ClaudePane;
import app.tessera.ui.McpPane;
import app.tessera.ui.ProgramLauncher;
import app.tessera.ui.SettingsPane;
import app.tessera.ui.SettingsTabs;
import app.tessera.ui.Themes;
import app.tessera.ui.WindowFileDialogs;
import app.tessera.ui.WindowPrompts;
import app.tessera.ui.Windows;
import app.tessera.ui.WorkspaceView;
import app.tessera.vault.AutoLock;
import app.tessera.vault.Fprintd;
import app.tessera.vault.QuickUnlock;
import app.tessera.vault.Vault;
import app.tessera.workspace.LayoutStore;
import app.tessera.workspace.TabId;
import app.tessera.workspace.SavedWorkspace;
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
import javafx.stage.Window;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static app.tessera.i18n.Texts.tr;

/** Application entry point: creates the services and the main windows. */
public final class TesseraApp extends Application {

    private static final Logger LOG = LoggerFactory.getLogger(TesseraApp.class);
    private static final javafx.util.Duration SYNC_CHECK = javafx.util.Duration.seconds(2);
    private static final javafx.util.Duration LOCK_CHECK = javafx.util.Duration.seconds(5);
    /** Distance between a window and the next one, which would otherwise hide it. */
    private static final double WINDOW_OFFSET = 30;
    private static final javafx.util.Duration LAYOUT_SAVE_DELAY = javafx.util.Duration.seconds(1);

    static void main(String[] args) {
        Texts.use(language());
        launch(TesseraApp.class, args);
    }

    /** Read before everything else. If it cannot be, {@link #start} shows the problem. */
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
    /** Color schemes of the hosts that have their own, by the key of their sessions. */
    private Map<String, TerminalColors> schemes = Map.of();
    private final CloudSync cloudSync =
            new CloudSync(SyncStore.ofUser(), vault, new AppData(), Platform::runLater);
    private Stage settingsWindow;
    private final CollapsedGroups collapsedGroups = new CollapsedGroups(CollapsedGroups.defaultFile());
    private final HostShortcuts hostShortcuts = HostShortcuts.ofUser();
    private Stage hostsWindow;
    /** Content of the hosts window and its data, while it is open. */
    private HostsPane hostsPane;
    private ProfileStore hostsStore;
    /** Content of the settings window, while it is open. */
    private SettingsTabs settingsTabs;
    private SettingsPane preferencesPane;
    private ColorsPane colorsPane;
    private EditorsPane editorsPane;
    private final List<MainWindow> mainWindows = new ArrayList<>();
    private final LastFolder lastFolder = new LastFolder(LastFolder.defaultFile());
    private final FileTools fileTools = new FileTools(
            new WindowFileDialogs(() -> current().stage(), themes, lastFolder),
            new PartialFiles(PartialFiles.defaultFile()), new Places(Places.defaultFile()),
            new Scratch(Scratch.defaultFolder()), LocalPrograms.installed(), ProgramLauncher.SYSTEM,
            () -> showEditors(current().stage()));
    private final Windows windows = new OpenWindows();
    /** What an assistant can do with the tabs and the terminals that the user sees. */
    private final AssistantTerminals terminals = new AssistantTerminals(
            () -> mainWindows.stream().map(MainWindow::workspace).toList(),
            () -> current().workspace(), view -> windows.show(view));
    /** Window used last, where hosts are opened. */
    private MainWindow lastUsed;
    /** While quitting, closing the windows one by one must not change the saved layout. */
    private boolean quitting;
    /** Lets assistants like Claude use Tessera. */
    private final McpService assistants = new McpService(McpSettings.defaultFile(),
            new McpActivity(McpActivity.defaultFile()), new AssistantBackend(),
            AppVersion.current());
    /** What the user sent to Claude, in any window. */
    private final TextHistory chatHistory = TextHistory.forClaude();
    /** Asks for the command to run in the terminals of a tab, with the ones run before. */
    private final CommandDialog commands = new CommandDialog(
            () -> current().stage(), themes::install, TextHistory.forCommands());
    /** The conversations with Claude, one for each window that opened one. */
    private final Map<WorkspaceView, ClaudePane> claudePanes = new HashMap<>();
    /** Claude Code in a terminal, with the tools of Tessera. */
    private final ClaudeCode claude = ClaudeCode.ofUser(assistants::running);
    /** The plugins, started before the windows open. */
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
        loadSchemes();
        openLayout(stage);
        saveLayout.setOnFinished(_ -> saveLayout());
        mainWindows.forEach(window -> window.workspace().setOnChange(saveLayout::playFromStart));
        assistants.start();
        LOG.info("Tessera started");
        settingsProblem.ifPresent(problem -> showError(stage, tr("app.settingsUnreadable"),
                tr("app.settingsUnreadableDetails", problem)));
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
        workspace.addMenuButton(FontAwesomeSolid.PLUG, tr("connectionsMenu.open"),
                connections(workspace)::items);
        workspace.addIconCommand(Command.HOSTS, FontAwesomeSolid.SERVER, this::showHosts);
        var lock = workspace.addIconCommand(Command.LOCK_VAULT, FontAwesomeSolid.LOCK_OPEN, vault::lock);
        workspace.addIconCommand(Command.CLAUDE, "✦", () -> toggleClaude(workspace));
        addPluginCommands(workspace, pluginWindow);
        workspace.addIconCommand(Command.SETTINGS, "⋮", () -> showPreferences(current().stage()));
        workspace.addShortcut(Command.CREDENTIALS, () -> showCredentials(current().stage()));
        workspace.addShortcut(Command.NEW_WINDOW, () -> windows.open().newTab());
        workspace.addShortcut(Command.QUIT, this::quit);
        workspace.apply(settings);
        workspace.setSchemes(schemes);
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
        stage.setTitle("Tessera");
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

    /** The saved hosts beside the tabs, which connect in this window without opening the list. */
    private ConnectionsMenu connections(WorkspaceView workspace) {
        return new ConnectionsMenu(sessions::hosts, hostShortcuts,
                profile -> workspace.openTab(sessions.saved(profile)), this::showHosts,
                problem -> showError(current().stage(), tr("app.hostsUnreadable"),
                        tr("app.fileUnchanged", problem)));
    }

    /** An open padlock locks the vault; a closed one, which cannot be used, says that it already is. */
    private static void showVault(WorkspaceView workspace, Button lock, boolean unlocked) {
        lock.setDisable(!unlocked);
        workspace.setCommandIcon(Command.LOCK_VAULT,
                unlocked ? FontAwesomeSolid.LOCK_OPEN : FontAwesomeSolid.LOCK);
    }

    /** The other windows stay open, so only the last one to close keeps its place in the layout. */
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
        var claudePane = claudePanes.remove(window.workspace());
        if (claudePane != null) {
            claudePane.close();
        }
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

    /** Closes every window, asking once. Unlike closing them one by one, all of them will open again. */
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

    /** Opens the saved hosts. Their colors are applied now, and after each change. */
    private ProfileStore openHosts() throws IOException {
        var store = ProfileStore.open(ProfileStore.defaultFile());
        store.setOnChange(() -> applySchemes(store.hosts()));
        applySchemes(store.hosts());
        return store;
    }

    private void applySchemes(List<HostProfile> hosts) {
        schemes = hosts.stream().filter(host -> host.colors() != null)
                .collect(Collectors.toUnmodifiableMap(SessionCatalog::keyOf, HostProfile::colors));
        mainWindows.forEach(open -> open.workspace().setSchemes(schemes));
    }

    /** Without the hosts, their terminals use the general scheme. The window of the hosts shows the problem. */
    private void loadSchemes() {
        try {
            openHosts();
        } catch (IOException e) {
            LOG.warn("Could not read the colors of the hosts", e);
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

    private void openSettings(Stage owner) {
        if (settingsWindow != null) {
            settingsWindow.toFront();
            settingsWindow.requestFocus();
            return;
        }
        var window = new Stage();
        settingsWindow = window;
        var preferences = new SettingsPane(settings, Appearance.fixedWidthFonts(),
                // This form does not include the colors, which may have changed while it was open.
                edited -> applySettings(edited.withColors(settings.colors()).withEditors(settings.editors())),
                window::close);
        var colors = new ColorsPane(settings.colors(),
                owner.getScene().getPreferences().getColorScheme() == ColorScheme.DARK,
                changed -> applySettings(settings.withColors(changed)),
                question -> confirm(window, question, tr("common.delete")));
        var editors = new EditorsPane(settings.editors(), Appearance.fixedWidthFonts(),
                changed -> applySettings(settings.withEditors(changed)));
        var credentials = new CredentialsPane(vault, quickUnlock,
                id -> ProfileStore.open(ProfileStore.defaultFile()).usersOf(id),
                System.getProperty("user.name"), current -> chooseKey(window, current),
                question -> confirm(window, question, tr("common.delete")));
        var backup = new BackupPane(new BackupService(new AppData(), vault), vault,
                name -> chooseBackupTarget(window, name), () -> chooseBackup(window));
        var cloud = new CloudPane(cloudSync, vault, () -> showCredentials(owner),
                (question, action) -> confirm(window, question, action));
        var assistantsPane = new McpPane(assistants, (question, action) -> confirm(window, question, action),
                () -> activityWindow().show(window));
        preferencesPane = preferences;
        colorsPane = colors;
        editorsPane = editors;
        settingsTabs = new SettingsTabs(preferences, colors, editors, credentials, backup, cloud);
        settingsTabs.addAssistants(assistantsPane);
        var pluginPages = pluginPages();
        pluginPages.forEach(settingsTabs::addPage);
        window.initOwner(owner);
        window.setTitle(tr("app.settingsTitle"));
        window.setScene(themes.install(new Scene(settingsTabs, 620, 660)));
        window.setOnHidden(_ -> {
            credentials.close();
            backup.close();
            cloud.close();
            assistantsPane.close();
            pluginPages.values().forEach(TesseraApp::closePage);
            settingsWindow = null;
            settingsTabs = null;
            preferencesPane = null;
            colorsPane = null;
            editorsPane = null;
        });
        prepare(window);
        window.show();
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

    /** Keeps the open windows up to date, or they would save the old data again. */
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
    }

    private ActivityWindow activityWindow;

    /** A saved tab whose kind is not known, like one of a plugin that is not loaded, keeps its place. */
    private TerminalSession.Factory restore(String key) {
        if (key.equals(ClaudeCode.KEY)) {
            return claude.factory();
        }
        var program = plugins.extensions().restorer(key);
        if (program.isPresent()) {
            return ProgramSessions.of(program.get().get());
        }
        try {
            return sessions.restore(key);
        } catch (IllegalArgumentException e) {
            LOG.warn("A saved tab cannot be opened again: {}", e.getMessage());
            return ProgramSessions.unavailable(key);
        }
    }

    /**
     * Shows the conversation with Claude beside the tabs of a window, or moves the keyboard to it.
     * When the keyboard is already there, hides it: the conversation goes on, and comes back.
     */
    private void toggleClaude(WorkspaceView workspace) {
        var stage = (Stage) workspace.getScene().getWindow();
        var pane = claudePanes.get(workspace);
        if (pane != null && workspace.sidePanel().isPresent()) {
            if (pane.isFocusWithin()) {
                workspace.setSidePanel(null);
            } else {
                pane.focusInput();
            }
            return;
        }
        if (pane == null) {
            offerServer(stage);
            pane = new ClaudePane(claude::chat, chatHistory, workspace::focusedTitle,
                    () -> workspace.openTab(claude.factory()), () -> signIn(workspace),
                    this::hostName, () -> activityWindow().show(current().stage()),
                    () -> workspace.setSidePanel(null));
            claudePanes.put(workspace, pane);
        }
        workspace.setSidePanel(pane);
        pane.focusInput();
    }

    /** The name of the saved host with this id, which is what Claude passes to the tools. */
    private Optional<String> hostName(String id) {
        try {
            var wanted = UUID.fromString(id);
            return sessions.hosts().stream().filter(host -> host.id().equals(wanted))
                    .map(HostProfile::name).findFirst();
        } catch (IllegalArgumentException | IOException _) {
            return Optional.empty();
        }
    }

    /** Signs in to Claude in a tab, which closes when it worked: the panel goes on by itself. */
    private void signIn(WorkspaceView workspace) {
        var tab = new AtomicReference<TabId>();
        tab.set(workspace.openTab(claude.signIn(() -> Platform.runLater(() -> {
            workspace.dropTab(tab.get());
            var pane = claudePanes.get(workspace);
            if (pane != null) {
                pane.signedIn();
            }
        }))));
    }

    /** Without the server Claude cannot use the hosts, so this offers to start it. */
    private void offerServer(Stage owner) {
        var current = assistants.settings();
        if (!current.enabled() && confirm(owner, tr("claudeCode.enableServer"), tr("claudeCode.enable"))) {
            try {
                assistants.apply(new McpSettings(true, current.port(), current.confirmConnections(),
                        current.otherServers(), current.token()));
            } catch (IOException e) {
                LOG.warn("Could not save the settings of the MCP server", e);
            }
            if (!assistants.problem().isEmpty()) {
                showError(owner, tr("claudeCode.serverProblem"), assistants.problem());
            }
        }
    }

    private ActivityWindow activityWindow() {
        if (activityWindow == null) {
            activityWindow = new ActivityWindow(assistants.activity(), themes::install);
        }
        return activityWindow;
    }

    // --- Plugins ---

    /** The buttons of the commands of plugins, before that of the settings, and their shortcuts. */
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

    /** The pages of the plugins for the settings window, by title; one that fails is left out. */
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

    /** What every plugin receives from the application. */
    private final class PluginServices implements AppServices {

        private final app.tessera.plugin.api.Windows windows = new app.tessera.plugin.api.Windows() {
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
                return TesseraApp.this.confirm(owner, question, action);
            }

            @Override
            public void showError(Window owner, String header, String details) {
                TesseraApp.this.showError(owner, header, details);
            }

            @Override
            public Scene style(Scene scene) {
                return themes.install(scene);
            }
        };

        @Override
        public app.tessera.plugin.api.Windows windows() {
            return windows;
        }

        @Override
        public Dialogs dialogs() {
            return dialogs;
        }
    }

    /** What assistants use: the same hosts, vault and connections as the terminals. */
    private final class AssistantBackend implements TesseraTools.Backend {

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

    /** Opens the windows of the previous session, or a window with a new tab. */
    private void openLayout(Stage first) {
        var saved = settings.restoreLayout() ? layout.load() : List.<SavedWorkspace>of();
        var stage = first;
        for (var window : saved) {
            if (window.tabs() == null || window.tabs().isEmpty()) {
                continue;
            }
            var workspace = openWindow(stage).workspace();
            try {
                workspace.restore(window, this::restore);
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

    private static Duration lockAfter(Settings settings) {
        return Duration.ofMinutes(settings.lockMinutes());
    }

    private void showError(Window owner, String header, String text) {
        var alert = new Alert(Alert.AlertType.ERROR, text);
        alert.initOwner(owner);
        themes.install(alert.getDialogPane().getScene());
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

    private void startSynchronization() {
        var check = new Timeline(new KeyFrame(SYNC_CHECK, _ -> cloudSync.tick(Duration.ofNanos(System.nanoTime()))));
        check.setCycleCount(Animation.INDEFINITE);
        check.play();
    }

    /** Opens hosts in the main window used last, which may not be the one that opened the list. */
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

    /** Opens the dialog in the last folder used, and remembers the folder of the chosen file. */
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
                new FileChooser.ExtensionFilter(tr("app.backupFilter"), "*" + Backup.EXTENSION),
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
        alert.setTitle("Tessera");
        alert.setHeaderText(null);
        // Enter must not confirm by accident.
        ((Button) alert.getDialogPane().lookupButton(proceed)).setDefaultButton(false);
        ((Button) alert.getDialogPane().lookupButton(keep)).setDefaultButton(true);
        return alert.showAndWait().filter(proceed::equals).isPresent();
    }
}
