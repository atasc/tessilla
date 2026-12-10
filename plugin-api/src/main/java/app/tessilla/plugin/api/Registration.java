package app.tessilla.plugin.api;

/**
 * Something a plugin added to Tessilla, which it can take away again.
 */
public interface Registration extends AutoCloseable {

  /**
   * Takes it away. Calling it again does nothing.
   */
  @Override
  void close();
}
