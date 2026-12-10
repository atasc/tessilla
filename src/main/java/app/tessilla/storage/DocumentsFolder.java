package app.tessilla.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Finds the documents folder of the user, whose name depends on the language of the desktop. */
public final class DocumentsFolder {

    private static final String VARIABLE = "XDG_DOCUMENTS_DIR";
    /** The only values allowed are absolute paths, and paths inside the home folder. */
    private static final Pattern LINE =
            Pattern.compile("\\s*" + VARIABLE + "\\s*=\\s*\"((?:\\$HOME)?/.*|\\$HOME)\"\\s*");

    private DocumentsFolder() {
    }

    /**
     * Returns the folder in the environment. Desktops usually do not set it there, but write it in
     * {@code user-dirs.dirs}, which comes next. The last choice is the home folder.
     */
    public static Path find(Map<String, String> environment, Path home) {
        var config = path(environment.getOrDefault("XDG_CONFIG_HOME", ""), home).orElse(home.resolve(".config"));
        return Stream.concat(
                        Stream.of(environment.getOrDefault(VARIABLE, "")),
                        configured(config.resolve("user-dirs.dirs")).stream())
                .flatMap(text -> path(text, home).stream())
                .filter(Files::isDirectory)
                .findFirst().orElse(home);
    }

    private static Optional<String> configured(Path file) {
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            // The desktop reads this file as a shell script, so the last line wins.
            return Files.readAllLines(file).stream()
                    .map(LINE::matcher).filter(line -> line.matches())
                    .map(line -> line.group(1).replaceAll("\\\\(.)", "$1"))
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
