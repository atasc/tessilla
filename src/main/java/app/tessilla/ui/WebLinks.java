package app.tessilla.ui;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;

/**
 * Opens web addresses in the browser of the desktop.
 */
final class WebLinks {

  private static final Logger LOG = LoggerFactory.getLogger(WebLinks.class);

  /**
   * The website of Tessilla.
   */
  static final String WEBSITE = "https://tessilla.app";

  private WebLinks() {
  }

  /**
   * Opens an address with the program that the desktop uses for it, without waiting for it.
   */
  static void browse(String address) {
    Thread.ofPlatform().daemon().name("tessilla-open-link").start(() -> {
      try {
        // macOS has "open" instead of "xdg-open".
        var opener = System.getProperty("os.name", "").startsWith("Mac") ? "open" : "xdg-open";
        var process = new ProcessBuilder(opener, address).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        if (process.waitFor() != 0) {
          LOG.warn("{} could not open a link, exit code {}", opener, process.exitValue());
        }
      } catch (IOException e) {
        LOG.warn("Could not open a link", e);
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      }
    });
  }
}
