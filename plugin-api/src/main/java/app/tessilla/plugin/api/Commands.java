package app.tessilla.plugin.api;

import java.util.function.Consumer;

/**
 * Commands, which the user runs with a shortcut or a button. Each appears in the list of shortcuts
 * of the settings, where the user can change its shortcut. Register them in
 * {@link TessillaPlugin#start}: the windows take them when they open.
 */
public interface Commands {

    /**
     * @param name            unique in the plugin, like {@code toggle}: Tessilla saves the shortcut of
     *                        the command as {@code <plugin id>.<name>}, so it must never change
     * @param label           what the user sees, in the list of shortcuts and as tooltip
     * @param defaultShortcut like {@code Ctrl+Shift+B}, or null for none. If another command has it
     *                        already, this one has none until the user chooses one
     * @param action          runs on the JavaFX thread, in the window where the user ran it
     */
    Command register(String name, String label, String defaultShortcut, Consumer<AppWindow> action);

    /** A command that was registered. */
    interface Command extends Registration {

        /** {@code <plugin id>.<name>}. */
        String id();
    }
}
