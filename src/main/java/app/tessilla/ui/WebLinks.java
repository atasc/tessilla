package app.tessilla.ui;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;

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
      // Windows has no "xdg-open": its shell opens the address, as a double click would.
      var os = System.getProperty("os.name", "");
      var command = os.startsWith("Windows") ? List.of("rundll32", "url.dll,FileProtocolHandler", address)
          : List.of(os.startsWith("Mac") ? "open" : "xdg-open", address);
      try {
        var process = new ProcessBuilder(command).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        if (process.waitFor() != 0) {
          LOG.warn("{} could not open a link, exit code {}", command.getFirst(), process.exitValue());
        }
      } catch (IOException e) {
        LOG.warn("Could not open a link", e);
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      }
    });
  }
}
