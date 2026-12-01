package app.tessera.settings;

import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * User preferences.
 *
 * @param fontFamily    font of the terminals, or an empty string to choose it automatically
 * @param lockMinutes   minutes without use after which the vault is locked
 * @param restoreLayout whether to open the tabs and panes of the previous session
 * @param theme         whether windows and terminals are light or dark
 * @param colors        colors of the terminals in both themes
 * @param shortcuts     shortcuts of the commands; those without an entry have none
 * @param transfers     greatest number of files that each file manager copies at the same time
 */
public record Settings(String fontFamily, int fontSize, int lockMinutes, boolean restoreLayout,
                       Theme theme, ColorSettings colors, Map<Command, Shortcut> shortcuts, int transfers) {

    public static final int MIN_FONT_SIZE = 8;
    public static final int MAX_FONT_SIZE = 40;
    public static final int MIN_LOCK_MINUTES = 1;
    public static final int MAX_LOCK_MINUTES = 480;

    public static final int MIN_TRANSFERS = 1;
    /** Servers usually allow ten channels for each connection: a terminal and the list of files use two. */
    public static final int MAX_TRANSFERS = 8;
    /** Leaves more channels for other terminals. */
    public static final int DEFAULT_TRANSFERS = 6;

    public static final Settings DEFAULT = new Settings("", 14, 15, true, Theme.SYSTEM, defaultShortcuts());

    /** Preferences with the default colors and number of files. */
    public Settings(String fontFamily, int fontSize, int lockMinutes, boolean restoreLayout,
                    Theme theme, Map<Command, Shortcut> shortcuts) {
        this(fontFamily, fontSize, lockMinutes, restoreLayout, theme, ColorSettings.DEFAULT, shortcuts,
                DEFAULT_TRANSFERS);
    }

    public Settings {
        Objects.requireNonNull(theme);
        Objects.requireNonNull(colors);
        fontFamily = fontFamily.strip();
        if (fontSize < MIN_FONT_SIZE || fontSize > MAX_FONT_SIZE) {
            throw new IllegalArgumentException(
                    "La dimensione del font deve essere tra " + MIN_FONT_SIZE + " e " + MAX_FONT_SIZE);
        }
        if (lockMinutes < MIN_LOCK_MINUTES || lockMinutes > MAX_LOCK_MINUTES) {
            throw new IllegalArgumentException("Il blocco del vault deve avvenire dopo "
                    + MIN_LOCK_MINUTES + "-" + MAX_LOCK_MINUTES + " minuti");
        }
        if (transfers < MIN_TRANSFERS || transfers > MAX_TRANSFERS) {
            throw new IllegalArgumentException("I file da copiare insieme devono essere tra "
                    + MIN_TRANSFERS + " e " + MAX_TRANSFERS);
        }
        var sorted = new EnumMap<Command, Shortcut>(Command.class);
        sorted.putAll(shortcuts);
        shortcuts = Collections.unmodifiableMap(sorted);
        var owners = new HashMap<Shortcut, Command>();
        shortcuts.forEach((command, shortcut) -> {
            var other = owners.put(shortcut, command);
            if (other != null) {
                throw new IllegalArgumentException(shortcut.label() + " è assegnata sia a \"" + other.label()
                        + "\" sia a \"" + command.label() + "\"");
            }
        });
    }

    public Settings withColors(ColorSettings newColors) {
        return new Settings(fontFamily, fontSize, lockMinutes, restoreLayout, theme, newColors, shortcuts, transfers);
    }

    public Settings withTransfers(int newTransfers) {
        return new Settings(fontFamily, fontSize, lockMinutes, restoreLayout, theme, colors, shortcuts, newTransfers);
    }

    public static Map<Command, Shortcut> defaultShortcuts() {
        var shortcuts = new EnumMap<Command, Shortcut>(Command.class);
        for (var command : Command.values()) {
            shortcuts.put(command, command.defaultShortcut());
        }
        return shortcuts;
    }
}
