package app.tessilla.plugin;

import app.tessilla.plugin.api.AppWindow;
import app.tessilla.plugin.api.Program;
import app.tessilla.settings.Command;
import javafx.scene.Node;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** What the plugins added to Tessilla, which the windows and the settings take. Used on the JavaFX thread. */
public final class Extensions {

    /**
     * A command of a plugin.
     *
     * @param action runs in the window where the user ran it
     */
    public record PluginCommand(Command command, Consumer<AppWindow> action) {
    }

    /** A page of the settings window. */
    public record Page(String title, Supplier<Node> page) {
    }

    private final List<PluginCommand> commands = new ArrayList<>();
    /** The symbols of the commands that have a button, in the order they were added. */
    private final Map<Command, String> buttons = new LinkedHashMap<>();
    private final Map<String, Supplier<Program>> restorers = new LinkedHashMap<>();
    private final List<Page> pages = new ArrayList<>();

    /** Every command of the plugins, in the order they were registered. */
    public List<PluginCommand> commands() {
        return List.copyOf(commands);
    }

    /** The symbol of the button of a command, if it has one. */
    public Optional<String> button(Command command) {
        return Optional.ofNullable(buttons.get(command));
    }

    /** What creates again the program of a saved tab, if a plugin knows its key. */
    public Optional<Supplier<Program>> restorer(String key) {
        return Optional.ofNullable(restorers.get(key));
    }

    public List<Page> pages() {
        return List.copyOf(pages);
    }

    void add(PluginCommand command) {
        commands.add(command);
    }

    void remove(PluginCommand command) {
        commands.remove(command);
        buttons.remove(command.command());
    }

    void addButton(Command command, String symbol) {
        if (commands.stream().noneMatch(entry -> entry.command().equals(command))) {
            throw new IllegalArgumentException("Unknown command: " + command);
        }
        if (buttons.putIfAbsent(command, symbol) != null) {
            throw new IllegalArgumentException("The command " + command + " already has a button");
        }
    }

    void removeButton(Command command) {
        buttons.remove(command);
    }

    void addRestorer(String key, Supplier<Program> program) {
        if (restorers.putIfAbsent(key, program) != null) {
            throw new IllegalArgumentException("Another plugin brings back the tabs with the key " + key);
        }
    }

    void removeRestorer(String key) {
        restorers.remove(key);
    }

    void add(Page page) {
        pages.add(page);
    }

    void remove(Page page) {
        pages.remove(page);
    }
}
