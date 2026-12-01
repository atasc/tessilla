package app.tessera.storage;

import java.nio.file.Path;

/** Tessera's own directories, following the XDG specification. */
public final class UserDirectories {

    private UserDirectories() {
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
                : Path.of(System.getProperty("user.home")).resolve(fallback);
        return base.resolve("tessera");
    }
}
