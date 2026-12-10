package app.tessilla.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Tessilla's own directories, following the XDG specification, and the home of the user. */
public final class UserDirectories {

    /** The name of the folders until version 0.28, when the application was called Tessera. */
    static final String OLD_NAME = "tessera";
    private static final String NAME = "tessilla";
    private static final Logger LOG = LoggerFactory.getLogger(UserDirectories.class);

    private UserDirectories() {
    }

    /**
     * Moves the folders of Tessera, the earlier name of the application, to those of Tessilla, so
     * that hosts, vault and settings are not lost. Called before anything reads them. A folder is
     * moved only if the new one does not exist yet.
     */
    public static void moveFromTessera() {
        for (var folder : List.of(config(), data(), cache(), state())) {
            moveFromTessera(folder.getParent());
        }
    }

    /** @return whether the folder of Tessera in {@code base} was moved */
    static boolean moveFromTessera(Path base) {
        var old = base.resolve(OLD_NAME);
        var current = base.resolve(NAME);
        if (!Files.isDirectory(old) || Files.exists(current)) {
            return false;
        }
        try {
            // In the same folder: a rename, which never leaves half of the files behind.
            Files.move(old, current, StandardCopyOption.ATOMIC_MOVE);
            LOG.info("Moved {} to {}", old, current);
            return true;
        } catch (IOException e) {
            LOG.warn("Could not move {} to {}", old, current, e);
            return false;
        }
    }

    /** The home of the user, which every path written with a {@code ~} starts from. */
    public static Path home() {
        return Path.of(System.getProperty("user.home"));
    }

    /**
     * Replaces a leading {@code ~} with the home of the user, as a shell does. Only {@code ~} alone
     * and {@code ~/} are replaced: {@code ~anna} is the home of another user, which Tessilla does not
     * look up, and is left as it is.
     */
    public static String expandTilde(String path) {
        return path.equals("~") || path.startsWith("~/")
                ? System.getProperty("user.home") + path.substring(1)
                : path;
    }

    public static Path config() {
        return resolve("XDG_CONFIG_HOME", ".config");
    }

    public static Path data() {
        return resolve("XDG_DATA_HOME", ".local/share");
    }

    /** For files that can be deleted at any time. */
    public static Path cache() {
        return resolve("XDG_CACHE_HOME", ".cache");
    }

    public static Path state() {
        return resolve("XDG_STATE_HOME", ".local/state");
    }

    private static Path resolve(String variable, String fallback) {
        return base(variable, fallback).resolve(NAME);
    }

    private static Path base(String variable, String fallback) {
        var configured = System.getenv(variable);
        // The specification says that relative paths must be ignored.
        return configured != null && Path.of(configured).isAbsolute()
                ? Path.of(configured)
                : home().resolve(fallback);
    }
}
