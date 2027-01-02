package app.tessilla.ui;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Shows notifications on the desktop, for when Tessilla is not in use. Only on Linux, with the program
 * that the desktops use for it.
 */
public final class DesktopNotices {

  private static final Logger LOG = LoggerFactory.getLogger(DesktopNotices.class);

  private DesktopNotices() {
  }

  static boolean available() {
    return System.getProperty("os.name", "").startsWith("Linux");
  }

  /**
   * Shows a notification without waiting for it. Nothing happens if the desktop cannot show it: the
   * tab says it anyway.
   */
  public static void show(String title, String text) {
    if (!available()) {
      return;
    }
    Thread.ofPlatform().daemon().name("tessilla-notice").start(() -> {
      try {
        var process = new ProcessBuilder(command(title, text, icon(System.getProperty("jpackage.app-path")))).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        if (process.waitFor() != 0) {
          LOG.info("notify-send could not show a notification, exit code {}", process.exitValue());
        }
      } catch (IOException e) {
        LOG.info("Could not show a notification: {}", e.getMessage());
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      }
    });
  }

  /**
   * The text comes from a program, maybe on a server: it is not an option, and the desktop, which
   * reads some HTML in it, must not find a link or an image.
   *
   * <p>The icon is a file, and not the "desktop-entry" of Tessilla: with that, GNOME removes the
   * notification as soon as notify-send ends, before the user can see it.
   */
  static List<String> command(String title, String text, Optional<Path> icon) {
    var command = new ArrayList<>(List.of("notify-send", "--app-name=Tessilla"));
    icon.ifPresent(file -> command.add("--icon=" + file));
    command.addAll(List.of("--", title,
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")));
    return command;
  }

  /**
   * The icon in the Linux packages, in {@code lib/app} beside the folder of the launcher.
   *
   * @param launcher the program that started Tessilla, or null if it does not come from a package
   */
  static Optional<Path> icon(String launcher) {
    return Optional.ofNullable(launcher)
        .map(path -> Path.of(path).resolveSibling("../lib/app/tessilla.png").normalize())
        .filter(Files::isRegularFile);
  }
}
