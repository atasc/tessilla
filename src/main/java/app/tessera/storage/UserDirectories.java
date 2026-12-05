package app.tessera.storage;

import java.nio.file.Path;

/** Tessera's own directories, following the XDG specification, and the home of the user. */
public final class UserDirectories {

    private UserDirectories() {
    }

    /** The home of the user, which every path written with a {@code ~} starts from. */
    public static Path home() {
        return Path.of(System.getProperty("user.home"));
    }

    /**
     * Replaces a leading {@code ~} with the home of the user, as a shell does. Only {@code ~} alone
     * and {@code ~/} are replaced: {@code ~anna} is the home of another user, which Tessera does not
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
        var configured = System.getenv(variable);
        // The specification says that relative paths must be ignored.
        var base = configured != null && Path.of(configured).isAbsolute()
                ? Path.of(configured)
                : home().resolve(fallback);
        return base.resolve("tessera");
    }
}
