package app.tessilla.plugin.api;

/** Buttons beside the tabs of every window, before the one of the settings. */
public interface Toolbar {

    /**
     * Shows a command as a button, whose tooltip says what it does and its shortcut. Call it in
     * {@link TessillaPlugin#start}.
     *
     * @param symbol a short text, like {@code ✦}, shown instead of the label of the command
     */
    Registration add(Commands.Command command, String symbol);
}
