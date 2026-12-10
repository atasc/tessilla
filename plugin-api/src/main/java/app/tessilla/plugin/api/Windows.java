package app.tessilla.plugin.api;

import java.util.List;
import java.util.Optional;

/**
 * The main windows of Tessilla. Use them on the JavaFX thread only.
 */
public interface Windows {

  List<AppWindow> all();

  /**
   * The window used last, if there is one.
   */
  Optional<AppWindow> current();
}
