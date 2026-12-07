package app.tessera.plugin.api;

import java.util.List;
import java.util.Optional;

/** The main windows of Tessera. Use them on the JavaFX thread only. */
public interface Windows {

    List<AppWindow> all();

    /** The window used last, if there is one. */
    Optional<AppWindow> current();
}
