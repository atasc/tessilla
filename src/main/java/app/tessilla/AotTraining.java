package app.tessilla;

import app.tessilla.settings.Command;
import app.tessilla.storage.UserDirectories;
import app.tessilla.ui.AssistantTerminals;
import app.tessilla.ui.WorkspaceView;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;

/**
 * A short start of Tessilla, made while the packages are built: it opens a terminal, a tab, the settings
 * and the hosts, then quits. The JVM records the classes that it loads, and at the exit writes them in
 * the AOT cache that the packages start with (Project Leyden): the next starts load and link those
 * classes from the cache, in about half the time. See TrainAotCache in build.gradle.
 * <p>
 * Only what every start does matters here, so it stays short and does not follow the details of the
 * interface. It runs only in a home prepared for it, with the file {@link #MARKER}, because it quits
 * Tessilla and leaves its windows as they are then.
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
  }

  private final App app;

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
    try {
      pause(2000);
      var terminals = app.terminals();
      var pane = terminals.tabs().getFirst().panes().getFirst().id();
      terminals.write(pane, "echo tessilla", true);
      pause(1000);
      press(Command.NEW_TAB);
      press(Command.SETTINGS);
      pause(1500);
      Platform.runLater(() -> app.current().shownPage().ifPresent(WorkspaceView.Page::close));
      press(Command.HOSTS);
      pause(1500);
    } catch (Exception e) {
      // What ran is in the cache all the same.
      LOG.error("The AOT training stopped early", e);
    }
    // The hosts, and any question asked meanwhile: they have an owner, unlike the main windows.
    Platform.runLater(() -> Window.getWindows().stream()
        .filter(window -> window instanceof Stage stage && stage.getOwner() != null)
        .map(Stage.class::cast).toList().forEach(Stage::close));
    pause(500);
    LOG.info("AOT training done");
    press(Command.QUIT);
    pause(EXIT_AFTER_MILLIS);
    LOG.warn("Tessilla did not end by itself after the AOT training: ending it");
    System.exit(0);
  }

  /**
   * Presses the default shortcut of a command in the window used last, as the user does.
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

  private static void pause(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
  }
}
