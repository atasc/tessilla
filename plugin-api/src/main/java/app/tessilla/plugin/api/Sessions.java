package app.tessilla.plugin.api;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Brings back the tabs of a plugin when Tessilla restarts. A saved tab whose key no plugin knows,
 * because its plugin is disabled, stays in its place and says so; it comes back with the plugin.
 */
public interface Sessions {

  /**
   * Call it in {@link TessillaPlugin#start}.
   *
   * @param key the {@link Program#key()} of the programs it creates; unique in Tessilla, so better
   *            starting with the id of the plugin
   */
  Registration restore(String key, Supplier<Program> program);

  /**
   * Brings back the tabs of the file stores whose {@link FileStore#key()} starts with a prefix. Call it
   * in {@link TessillaPlugin#start}.
   *
   * @param prefix unique in Tessilla, so better the id of the plugin followed by a separator
   * @param store  receives the whole key; it may throw {@link IllegalArgumentException} for a key it
   *               does not know any more, and the tab then says so
   * @since 1.1
   */
  Registration restoreFiles(String prefix, Function<String, FileStore> store);
}
