package app.tessera.plugin.api;

import java.util.function.Supplier;

/**
 * Brings back the tabs of a plugin when Tessera restarts. A saved tab whose key no plugin knows,
 * because its plugin is disabled, stays in its place and says so; it comes back with the plugin.
 */
public interface Sessions {

    /**
     * Call it in {@link TesseraPlugin#start}.
     *
     * @param key the {@link Program#key()} of the programs it creates; unique in Tessera, so better
     *            starting with the id of the plugin
     */
    Registration restore(String key, Supplier<Program> program);
}
