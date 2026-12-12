package app.tessilla.assistant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The web addresses and the files of this computer that Claude writes, opened with the programs of
 * the desktop.
 */
final class Links {

  private static final Logger LOG = LoggerFactory.getLogger(Links.class);
  /**
   * A web address in the text; the punctuation of the sentence after it goes with {@link #trimEnd}.
   */
  static final Pattern WEB = Pattern.compile("https?://[^\\s<>\"'`]+", Pattern.CASE_INSENSITIVE);
  private static final String OS = System.getProperty("os.name", "");

  private Links() {
  }

  static String trimEnd(String address) {
    var end = address.length();
    while (end > 0 && ".,;:!?)]}".indexOf(address.charAt(end - 1)) >= 0) {
      // A parenthesis that opened in the address belongs to it, as in Wikipedia.
      if (address.charAt(end - 1) == ')' && address.substring(0, end).chars().filter(c -> c == '(').count()
          >= address.substring(0, end).chars().filter(c -> c == ')').count()) {
        break;
      }
      end--;
    }
    return address.substring(0, end);
  }

  /**
   * What the text points to when it is all a web address, or a file or folder that exists in the home
   * of the user on this computer. Claude also names files of the hosts: /etc or /var/log exist here
   * too, but they are rarely the ones it means.
   */
  static Optional<String> target(String text, Path home) {
    var trimmed = text.strip();
    if (trimmed.isEmpty() || trimmed.contains("\n")) {
      return Optional.empty();
    }
    if (WEB.matcher(trimmed).matches()) {
      return Optional.of(trimmed);
    }
    var name = trimmed.startsWith("~/") ? home + trimmed.substring(1) : trimmed;
    try {
      var file = Path.of(name).normalize();
      if (file.isAbsolute() && file.startsWith(home) && !file.equals(home) && Files.exists(file)) {
        return Optional.of(file.toString());
      }
    } catch (InvalidPathException _) {
      // Not a file name.
    }
    return Optional.empty();
  }

  /**
   * Opens an address or a file with the program that the desktop uses for it, without waiting for it.
   */
  static void open(String target) {
    Thread.ofPlatform().daemon().name("tessilla-assistant-open").start(() -> {
      var command = OS.startsWith("Windows") ? List.of("rundll32", "url.dll,FileProtocolHandler", target)
          : List.of(OS.startsWith("Mac") ? "open" : "xdg-open", target);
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
