package app.tessilla.plugin.api;

/**
 * The version of this API, which every plugin declares in its descriptor.
 *
 * <p>A new minor version only adds: a plugin compiled against 1.2 works with 1.3, not with 1.1. A new
 * major version breaks the plugins compiled against the previous one, and Tessilla leaves them out.
 */
public final class PluginApi {

  public static final int MAJOR = 1;
  public static final int MINOR = 0;

  /**
   * As plugins write it in their descriptor.
   */
  public static final String VERSION = MAJOR + "." + MINOR;

  /**
   * The file that describes a plugin, at the root of its JAR.
   */
  public static final String DESCRIPTOR = "META-INF/tessilla-plugin.properties";

  private PluginApi() {
  }
}
