package app.tessera.plugin.api;

import java.io.IOException;
import java.nio.file.Path;

/**
 * The folders of a plugin, named after its id, which are created when asked for. Removing a plugin
 * leaves them.
 */
public interface PluginStore {

    /** For settings. */
    Path configFolder() throws IOException;

    /** For data that the user would miss, like a history. */
    Path stateFolder() throws IOException;

    /** For files that can be deleted at any time. */
    Path cacheFolder() throws IOException;
}
