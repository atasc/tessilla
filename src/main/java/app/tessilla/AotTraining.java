package app.tessilla;

import app.tessilla.mcp.TerminalTools;
import app.tessilla.mcp.ToolException;
import app.tessilla.profile.SessionCatalog;
import app.tessilla.settings.Command;
import app.tessilla.ssh.KnownHosts;
import app.tessilla.ssh.SshHost;
import app.tessilla.ssh.SshKeys;
import app.tessilla.storage.UserDirectories;
import app.tessilla.ui.AssistantTerminals;
import app.tessilla.ui.SettingsTabs;
import app.tessilla.ui.WorkspaceView;
import app.tessilla.vault.Secret;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.auth.pubkey.AcceptAllPublickeyAuthenticator;
import org.apache.sshd.server.shell.InteractiveProcessShellFactory;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * A short session in which Tessilla uses its main parts by itself, while the packages are built. The
 * JVM records the classes that it loads and how its methods run, and at the exit writes them in the
 * AOT cache that the packages start with (Project Leyden): the next starts load and link those classes
 * from the cache, and the windows used here open faster the first time. See TrainAotCache in
 * build.gradle.
 * <p>
 * It uses only this computer: the SSH terminals and files connect to a server that it starts itself on
 * the loopback interface. It runs only in a home prepared for it, with the file {@link #MARKER}, because
 * it writes an SSH key and {@code known_hosts} there.
 */
final class AotTraining {

  /**
   * The system property that starts it.
   */
  static final String PROPERTY = "tessilla.aotTraining";
  /**
   * The file that must be in the home of the user, so that no real home is ever changed.
   */
  static final String MARKER = ".tessilla-aot-training";
  private static final Logger LOG = LoggerFactory.getLogger(AotTraining.class);
  private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
  /**
   * After the windows close, the JVM may still wait for threads of the terminals: then it is ended.
   */
  private static final long EXIT_AFTER_MILLIS = 15_000;

  /**
   * What the training needs of the application.
   */
  interface App {

    /**
     * The window used last.
     */
    WorkspaceView current();

    AssistantTerminals terminals();

    SessionCatalog sessions();

    void showLayouts();
  }

  private final App app;
  private final Path home = UserDirectories.home();

  private AotTraining(App app) {
    this.app = app;
  }

  static boolean requested() {
    return Boolean.getBoolean(PROPERTY);
  }

  /**
   * Starts the training in the background, once the windows are open. It ends Tessilla.
   */
  static void start(App app) {
    if (!Files.exists(UserDirectories.home().resolve(MARKER))) {
      LOG.error("No AOT training: {} has no {}, and it is not a home made for it", UserDirectories.home(), MARKER);
      Platform.exit();
      return;
    }
    Thread.ofPlatform().daemon().name("aot-training").start(() -> new AotTraining(app).run());
  }

  private void run() {
    LOG.info("AOT training started");
    long started = System.nanoTime();
    try (var server = new TrainingServer(home.resolve("files"))) {
      pause(2000);
      step("local terminals");
      localTerminals();
      step("shared windows");
      sharedWindows();
      step("SSH");
      ssh(server.port());
      step("windows");
      windows();
    } catch (Exception e) {
      // What ran is in the cache all the same.
      LOG.error("The AOT training stopped early", e);
    }
    LOG.info("AOT training done in {} s", TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started));
    press(Command.QUIT);
    pause(EXIT_AFTER_MILLIS);
    LOG.warn("Tessilla did not end by itself after the AOT training: ending it");
    System.exit(0);
  }

  // --- Steps ---

  private void localTerminals() throws ToolException {
    var terminals = app.terminals();
    var first = firstPane();
    type(first, WINDOWS ? "dir" : "ls -la /");
    type(first, WINDOWS ? "for /L %i in (1,1,300) do @echo line %i" : "for i in $(seq 1 2000); do echo line $i; done");
    var right = terminals.split(first, "right", app.sessions().local()).id();
    type(right, WINDOWS ? "ver" : "uname -a");
    var below = terminals.split(right, "below", app.sessions().local()).id();
    type(below, "echo tessilla");
    for (var command : List.of(Command.MAXIMIZE, Command.MAXIMIZE, Command.FOCUS_LEFT, Command.FOCUS_RIGHT,
        Command.SWAP_LEFT, Command.SWAP_RIGHT, Command.SPLIT_BELOW, Command.CLOSE_PANE)) {
      press(command);
    }
    terminals.move(below, "new_tab");
    pause(700);
    press(Command.NEW_TAB);
    for (var command : List.of(Command.MOVE_TAB_LEFT, Command.MOVE_TAB_RIGHT, Command.PREVIOUS_TAB,
        Command.NEXT_TAB, Command.MOVE_TAB_LEFT)) {
      press(command);
    }
    var tabs = terminals.tabs();
    terminals.renameTab(tabs.getFirst().id(), "Training");
    terminals.move(right, tabs.getLast().id());
    pause(700);
    // The files of this computer beside a terminal.
    terminals.focus(first);
    press(Command.FILE_MANAGER);
    pause(1500);
    press(Command.FILE_MANAGER);
  }

  private void sharedWindows() {
    press(Command.HOSTS);
    pause(1500);
    onJavaFx(() -> otherWindows().forEach(window -> window.getScene().getRoot().lookupAll(".text-field")
        .forEach(field -> ((TextField) field).setText("training"))));
    pause(1000);
    closeOtherWindows();

    press(Command.SETTINGS);
    pause(1500);
    var settings = onJavaFx(() -> app.current().getScene().getRoot().lookupAll(".tab-pane").stream()
        .filter(SettingsTabs.class::isInstance).map(SettingsTabs.class::cast).findFirst().orElse(null));
    if (settings != null) {
      int count = onJavaFx(() -> settings.getTabs().size());
      for (int tab = 0; tab < count; tab++) {
        int selected = tab;
        onJavaFx(() -> settings.getSelectionModel().select(selected));
        pause(800);
      }
      onJavaFx(() -> app.current().shownPage().ifPresent(WorkspaceView.Page::close));
      pause(700);
    }

    onJavaFx(app::showLayouts);
    pause(1500);
    closeOtherWindows();

    // The panel of the assistant, from its plugin. The first time, it asks whether to let Claude in.
    Command.find("assistant.toggle").ifPresent(toggle -> {
      press(toggle);
      pause(1500);
      closeOtherWindows();
      pause(1000);
      press(toggle);
      closeOtherWindows();
    });
    press(Command.FORWARDS);
    pause(1000);
    closeOtherWindows();
  }

  private void ssh(int port) throws IOException, ToolException {
    var terminals = app.terminals();
    var host = SshHost.parse("training@127.0.0.1:" + port, "training");
    var session = app.sessions().quick(host);
    var pane = terminals.openTab(session).id();
    waitForText(pane);
    type(pane, WINDOWS ? "dir" : "ls -la; echo ssh");
    // The same connection, as a split does.
    var beside = terminals.split(pane, "right", session).id();
    waitForText(beside);
    type(beside, "echo shared");
    // Remote files beside the terminal, and in a tab of their own.
    terminals.focus(pane);
    press(Command.FILE_MANAGER);
    pause(3000);
    terminals.openFiles(session);
    pause(3000);
  }

  private void windows() throws ToolException {
    var terminals = app.terminals();
    press(Command.NEW_WINDOW);
    pause(1500);
    type(firstPaneOf(terminals.tabs().getLast()), "echo window");
    var moved = firstPane();
    terminals.move(moved, "new_window");
    pause(1500);
  }

  // --- Helpers ---

  private static void step(String name) {
    LOG.info("AOT training: {}", name);
  }

  private String firstPane() throws ToolException {
    return firstPaneOf(app.terminals().tabs().getFirst());
  }

  private static String firstPaneOf(TerminalTools.Workspaces.Tab tab) {
    return tab.panes().getFirst().id();
  }

  private void type(String pane, String command) throws ToolException {
    app.terminals().write(pane, command, true);
    pause(1200);
  }

  /**
   * Waits for a remote terminal to show something, that is to be connected.
   */
  private void waitForText(String pane) throws ToolException {
    for (int attempt = 0; attempt < 100; attempt++) {
      if (!app.terminals().read(pane, 5).isBlank()) {
        return;
      }
      pause(100);
    }
    LOG.warn("The terminal {} of the AOT training shows nothing", pane);
  }

  /**
   * Presses the default shortcut of a command in the window used last, as the user does. A question
   * that it asks stays open until {@link #closeOtherWindows}.
   */
  private void press(Command command) {
    var shortcut = command.defaultShortcut();
    if (shortcut == null) {
      return;
    }
    // Not waited for: a command can ask something, and wait for the answer.
    Platform.runLater(() -> Event.fireEvent(app.current(), new KeyEvent(KeyEvent.KEY_PRESSED, "", "",
        shortcut.key(), shortcut.shift(), shortcut.ctrl(), shortcut.alt(), false)));
    pause(700);
  }

  /**
   * The windows of hosts, layouts and so on, which have an owner, unlike the main ones.
   */
  private static List<Stage> otherWindows() {
    return Window.getWindows().stream()
        .filter(window -> window instanceof Stage stage && stage.getOwner() != null)
        .map(Stage.class::cast).toList();
  }

  private void closeOtherWindows() {
    onJavaFx(() -> {
      otherWindows().forEach(Stage::close);
      return null;
    });
    pause(500);
  }

  private static void onJavaFx(Runnable action) {
    onJavaFx(() -> {
      action.run();
      return null;
    });
  }

  private static <T> T onJavaFx(Supplier<T> action) {
    var result = new CompletableFuture<T>();
    Platform.runLater(() -> {
      try {
        result.complete(action.get());
      } catch (RuntimeException e) {
        result.completeExceptionally(e);
      }
    });
    return result.join();
  }

  private static void pause(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * An SSH and SFTP server on the loopback interface, with a shell of this computer, that accepts any key.
   * Its host key goes in {@code known_hosts}, and a key of the user is made, as on a real computer.
   */
  private final class TrainingServer implements AutoCloseable {

    private final SshServer server = SshServer.setUpDefaultServer();

    TrainingServer(Path files) throws IOException, GeneralSecurityException {
      Files.createDirectories(files);
      for (int i = 1; i <= 20; i++) {
        Files.writeString(files.resolve("file-" + i + ".txt"), "Tessilla ".repeat(i * 50));
      }
      Files.createDirectories(files.resolve("folder"));
      var key = home.resolve(".ssh").resolve("id_ed25519");
      if (!Files.exists(key)) {
        SshKeys.generate(key, new Secret(""), "aot-training");
      }
      KeyPair hostKey = KeyPairGenerator.getInstance("EC").generateKeyPair();
      server.setHost("127.0.0.1");
      server.setPort(0);
      server.setKeyPairProvider(KeyPairProvider.wrap(hostKey));
      server.setPublickeyAuthenticator(AcceptAllPublickeyAuthenticator.INSTANCE);
      server.setPasswordAuthenticator(null);
      server.setKeyboardInteractiveAuthenticator(null);
      server.setShellFactory(InteractiveProcessShellFactory.INSTANCE);
      server.setSubsystemFactories(List.of(new SftpSubsystemFactory()));
      server.setFileSystemFactory(new VirtualFileSystemFactory(files));
      server.start();
      new KnownHosts(home.resolve(".ssh").resolve("known_hosts"), List.of())
          .add(SshHost.parse("training@127.0.0.1:" + server.getPort(), "training"), hostKey.getPublic());
    }

    int port() {
      return server.getPort();
    }

    @Override
    public void close() throws IOException {
      server.stop(true);
    }
  }
}
