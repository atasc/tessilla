package app.tessilla.plugin;

import java.nio.file.Path;

/**
 * A plugin that Tessilla found, and what became of it.
 *
 * @param id      as the descriptor says, or the name of the file when the descriptor cannot be read
 * @param source  the JAR or folder of an external plugin; for a built-in one, where its descriptor is
 * @param problem why it is not active, for the states that have one; otherwise empty
 */
public record PluginStatus(String id, String name, String version, boolean builtIn, Path source, State state,
                           String problem) {

  public enum State {
    ACTIVE,
    /**
     * Turned off by the user.
     */
    DISABLED,
    /**
     * External, and Tessilla was started with {@code --safe-mode}.
     */
    SAFE_MODE,
    /**
     * Made for another version of the API or of Java.
     */
    INCOMPATIBLE,
    /**
     * Its descriptor is missing or wrong.
     */
    INVALID,
    /**
     * Another plugin with the same id was found first.
     */
    DUPLICATE,
    /**
     * It threw while it was created or started.
     */
    FAILED
  }
}
