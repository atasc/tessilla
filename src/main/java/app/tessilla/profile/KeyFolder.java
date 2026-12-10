package app.tessilla.profile;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/** Chooses the folder where the user starts looking for a private key. */
public final class KeyFolder {

    private KeyFolder() {
    }

    /**
     * Returns the folder of the given key, even if the key no longer exists, or the folder itself if
     * the text is one. Otherwise returns the usual folder of the keys, if there is one.
     */
    public static Optional<Path> of(String text, Path home) {
        return Stream.concat(written(text.strip(), home), Stream.of(home.resolve(".ssh")))
                .filter(Files::isDirectory)
                .findFirst();
    }

    private static Stream<Path> written(String text, Path home) {
        try {
            var path = text.startsWith("~/") ? home.resolve(text.substring(2)) : Path.of(text);
            // A relative path would depend on where Tessilla was started.
            return path.isAbsolute()
                    ? Stream.iterate(path, Objects::nonNull, Path::getParent).limit(2)
                    : Stream.empty();
        } catch (InvalidPathException _) {
            return Stream.empty();
        }
    }
}
