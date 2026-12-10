package app.tessilla.plugin.api;

/**
 * The entry point of a plugin. Tessilla creates it once, with its public constructor without
 * parameters, and names it in the {@code class} entry of {@code META-INF/tessilla-plugin.properties}.
 *
 * <p>Both methods are called on the JavaFX thread. A plugin that throws from {@link #start} is left
 * out until Tessilla starts again; the others go on.
 */
public interface TessillaPlugin {

  /**
   * Called when Tessilla starts, before the windows open.
   */
  void start(PluginContext context) throws Exception;

  /**
   * Called when Tessilla quits, in the reverse order of {@link #start}.
   */
  default void stop() throws Exception {
  }
}
