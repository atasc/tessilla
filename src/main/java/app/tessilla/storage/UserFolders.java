package app.tessilla.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Finds the common folders of the user, whose names depend on the language of the desktop.
 */
public final class UserFolders {

  /**
   * In the order in which they are shown.
   */
  public enum Kind {
    DESKTOP("Desktop"), DOCUMENTS("Documents"), DOWNLOAD("Downloads"), PICTURES("Pictures"), MUSIC("Music"),
    VIDEOS("Videos", "Movies");

    private final List<String> usualNames;

    Kind(String... usualNames) {
      this.usualNames = List.of(usualNames);
    }

    private String variable() {
      return "XDG_" + name() + "_DIR";
    }
  }

  /**
   * The only values allowed are absolute paths, and paths inside the home folder.
   */
  private static final Pattern LINE =
      Pattern.compile("\\s*(XDG_[A-Z]+_DIR)\\s*=\\s*\"((?:\\$HOME)?/.*|\\$HOME)\"\\s*");

  private UserFolders() {
  }

  /**
   * Returns a folder, if it exists. Windows and macOS do not say where it is, but the name on the
   * disk is always the English one. A desktop that has no such folder gives the home folder instead,
   * which is left out.
   */
  public static Optional<Path> find(Kind kind, Map<String, String> environment, Path home) {
    var chosen = configured(kind, environment, home);
    return (chosen.isPresent() ? chosen
        : kind.usualNames.stream().map(home::resolve).filter(Files::isDirectory).findFirst())
        .filter(folder -> !folder.equals(home));
  }

  /**
   * Returns the folder in the environment. Desktops usually do not set it there, but write it in
   * {@code user-dirs.dirs}, which comes next.
   */
  static Optional<Path> configured(Kind kind, Map<String, String> environment, Path home) {
    var config = path(environment.getOrDefault("XDG_CONFIG_HOME", ""), home).orElse(home.resolve(".config"));
    return Stream.concat(
            Stream.of(environment.getOrDefault(kind.variable(), "")),
            written(kind, config.resolve("user-dirs.dirs")).stream())
        .flatMap(text -> path(text, home).stream())
        .filter(Files::isDirectory)
        .findFirst();
  }

  private static Optional<String> written(Kind kind, Path file) {
    if (!Files.isRegularFile(file)) {
      return Optional.empty();
    }
    try {
      // The desktop reads this file as a shell script, so the last line wins.
      return Files.readAllLines(file).stream()
          .map(LINE::matcher).filter(line -> line.matches() && line.group(1).equals(kind.variable()))
          .map(line -> line.group(2).replaceAll("\\\\(.)", "$1"))
          .reduce((_, last) -> last);
    } catch (IOException _) {
      return Optional.empty();
    }
  }

  private static Optional<Path> path(String text, Path home) {
    try {
      var path = text.equals("$HOME") || text.startsWith("$HOME/")
          ? Path.of(home + text.substring("$HOME".length()))
          : Path.of(text);
      return Optional.of(path).filter(Path::isAbsolute);
    } catch (InvalidPathException _) {
      return Optional.empty();
    }
  }
}
