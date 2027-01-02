package app.tessilla.ui;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;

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
        var process = new ProcessBuilder(command(title, text)).redirectErrorStream(true)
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
   * The icon is that of the file that the Linux packages install in the menu.
   */
  static List<String> command(String title, String text) {
    return List.of("notify-send", "--app-name=Tessilla", "--hint=string:desktop-entry:tessilla-tessilla", "--", title,
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"));
  }
}
