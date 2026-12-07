package app.tessera.settings;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static app.tessera.i18n.Texts.tr;

/**
 * Something the user can do with a shortcut: those of Tessera, then those of the plugins, in the order
 * they were registered. The names are saved in files: do not change them.
 */
public final class Command implements Comparable<Command> {

    private static final Logger LOG = LoggerFactory.getLogger(Command.class);
    /** The commands of plugins are named {@code <plugin id>.<name>}, unlike those of Tessera. */
    private static final Pattern PLUGIN_NAME = Pattern.compile("[a-z][a-z0-9-]*(\\.[a-z][a-z0-9-]*)+");
    private static final List<Command> ALL = new CopyOnWriteArrayList<>();
    private static int next;

    public static final Command NEW_TAB = core("NEW_TAB", "command.newTab", "Ctrl+Shift+T");
    public static final Command CLOSE_PANE = core("CLOSE_PANE", "command.closePane", "Ctrl+Shift+W");
    public static final Command SPLIT_RIGHT = core("SPLIT_RIGHT", "command.splitRight", "Ctrl+Shift+E");
    public static final Command SPLIT_BELOW = core("SPLIT_BELOW", "command.splitBelow", "Ctrl+Shift+O");
    public static final Command MAXIMIZE = core("MAXIMIZE", "command.maximize", "Ctrl+Shift+M");
    public static final Command FILE_MANAGER = core("FILE_MANAGER", "command.fileManager", "Ctrl+Shift+D");
    public static final Command COPY = core("COPY", "command.copy", "Ctrl+Shift+C");
    public static final Command PASTE = core("PASTE", "command.paste", "Ctrl+Shift+V");
    public static final Command RUN_ON_ALL = core("RUN_ON_ALL", "command.runOnAll", "Ctrl+Shift+X");
    public static final Command NEW_WINDOW = core("NEW_WINDOW", "command.newWindow", "Ctrl+Shift+I");
    public static final Command MOVE_TO_NEW_WINDOW = core("MOVE_TO_NEW_WINDOW", "command.moveToNewWindow", "Ctrl+Shift+J");
    public static final Command MOVE_TO_NEW_TAB = core("MOVE_TO_NEW_TAB", "command.moveToNewTab", "Ctrl+Shift+N");
    public static final Command RENAME_TAB = core("RENAME_TAB", "command.renameTab", "Ctrl+Shift+R");
    public static final Command PREVIOUS_TAB = core("PREVIOUS_TAB", "command.previousTab", "Ctrl+PAGE_UP");
    public static final Command NEXT_TAB = core("NEXT_TAB", "command.nextTab", "Ctrl+PAGE_DOWN");
    public static final Command MOVE_TAB_LEFT = core("MOVE_TAB_LEFT", "command.moveTabLeft", "Ctrl+Shift+PAGE_UP");
    public static final Command MOVE_TAB_RIGHT = core("MOVE_TAB_RIGHT", "command.moveTabRight", "Ctrl+Shift+PAGE_DOWN");
    public static final Command FOCUS_LEFT = core("FOCUS_LEFT", "command.focusLeft", "Alt+LEFT");
    public static final Command FOCUS_RIGHT = core("FOCUS_RIGHT", "command.focusRight", "Alt+RIGHT");
    public static final Command FOCUS_UP = core("FOCUS_UP", "command.focusUp", "Alt+UP");
    public static final Command FOCUS_DOWN = core("FOCUS_DOWN", "command.focusDown", "Alt+DOWN");
    public static final Command SWAP_LEFT = core("SWAP_LEFT", "command.swapLeft", "Alt+Shift+LEFT");
    public static final Command SWAP_RIGHT = core("SWAP_RIGHT", "command.swapRight", "Alt+Shift+RIGHT");
    public static final Command SWAP_UP = core("SWAP_UP", "command.swapUp", "Alt+Shift+UP");
    public static final Command SWAP_DOWN = core("SWAP_DOWN", "command.swapDown", "Alt+Shift+DOWN");
    public static final Command FILES = core("FILES", "command.files", "Ctrl+Shift+S");
    public static final Command FORWARDS = core("FORWARDS", "command.forwards", "Ctrl+Shift+G");
    public static final Command HOSTS = core("HOSTS", "command.hosts", "Ctrl+Shift+H");
    public static final Command CREDENTIALS = core("CREDENTIALS", "command.credentials", "Ctrl+Shift+K");
    public static final Command LOCK_VAULT = core("LOCK_VAULT", "command.lockVault", "Ctrl+Shift+L");
    public static final Command CLAUDE = core("CLAUDE", "command.claude", "Ctrl+Shift+B");
    public static final Command SETTINGS = core("SETTINGS", "command.settings", "Ctrl+Shift+P");
    public static final Command QUIT = core("QUIT", "command.quit", "Ctrl+Shift+Q");

    private final String name;
    private final Supplier<String> label;
    private final Shortcut defaultShortcut;
    private final int order;

    private Command(String name, Supplier<String> label, Shortcut defaultShortcut) {
        this.name = name;
        this.label = label;
        this.defaultShortcut = defaultShortcut;
        this.order = next++;
    }

    private static Command core(String name, String key, String defaultShortcut) {
        var command = new Command(name, () -> tr(key), Shortcut.parse(defaultShortcut));
        ALL.add(command);
        return command;
    }

    /**
     * Adds the command of a plugin. If another command has its default shortcut, it has none: the
     * user can choose one in the settings.
     *
     * @param name            {@code <plugin id>.<name>}
     * @param defaultShortcut null for none
     * @throws IllegalArgumentException if the name is not valid or is taken
     */
    public static synchronized Command register(String name, String label, Shortcut defaultShortcut) {
        Objects.requireNonNull(label);
        if (!PLUGIN_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Not a valid name for the command of a plugin: " + name);
        }
        if (find(name).isPresent()) {
            throw new IllegalArgumentException("There is already a command named " + name);
        }
        var shortcut = defaultShortcut;
        if (shortcut != null) {
            var owner = ALL.stream().filter(other -> defaultShortcut.equals(other.defaultShortcut)).findFirst();
            if (owner.isPresent()) {
                LOG.warn("The command {} has no shortcut, because {} is the one of {}", name, shortcut,
                        owner.get().name);
                shortcut = null;
            }
        }
        var command = new Command(name, () -> label, shortcut);
        ALL.add(command);
        return command;
    }

    /** Removes the command of a plugin. */
    public static synchronized void unregister(Command command) {
        if (command.isPlugin()) {
            ALL.remove(command);
        }
    }

    /** Every command, those of Tessera first. */
    public static List<Command> values() {
        return List.copyOf(ALL);
    }

    /** @throws IllegalArgumentException if there is no such command */
    public static Command valueOf(String name) {
        return find(name).orElseThrow(() -> new IllegalArgumentException("No command named " + name));
    }

    public static Optional<Command> find(String name) {
        return ALL.stream().filter(command -> command.name.equals(name)).findFirst();
    }

    public String name() {
        return name;
    }

    public String label() {
        return label.get();
    }

    /** The shortcut it has until the user chooses another, or null for none. */
    public Shortcut defaultShortcut() {
        return defaultShortcut;
    }

    /** Whether a plugin added it. */
    public boolean isPlugin() {
        return name.indexOf('.') >= 0;
    }

    @Override
    public int compareTo(Command other) {
        return Integer.compare(order, other.order);
    }

    @Override
    public String toString() {
        return name;
    }
}
