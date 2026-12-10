package app.tessilla.plugin.api;

import javafx.scene.Node;

import java.util.function.Supplier;

/** Pages of the settings window, after those of Tessilla. */
public interface SettingsPages {

    /**
     * Call it in {@link TessillaPlugin#start}.
     *
     * @param page creates the page each time the window opens; if it is {@link AutoCloseable}, it is
     *             closed when the window closes
     */
    Registration add(String title, Supplier<Node> page);
}
