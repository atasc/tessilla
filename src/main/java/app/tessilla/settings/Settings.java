package app.tessilla.settings;

import app.tessilla.i18n.Language;

import java.util.*;

import static app.tessilla.i18n.Texts.tr;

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
 * @param language      language of the texts, used the next time Tessilla starts
 * @param confirmClose  whether to ask before closing a pane, tab or window with an active program or connection
 * @param editors       how remote files are edited
 * @param checkUpdates  whether to ask GitHub, when Tessilla starts, if a newer version was published
 * @param desktopNotices whether the desktop shows the notifications of the programs while Tessilla is not in use
 */
public record Settings(String fontFamily, int fontSize, int lockMinutes, boolean restoreLayout,
                       Theme theme, ColorSettings colors, Map<Command, Shortcut> shortcuts, int transfers,
                       Language language, boolean confirmClose, EditorSettings editors, boolean checkUpdates,
                       boolean nativeWindow, boolean desktopNotices) {

  public static final int MIN_FONT_SIZE = 8;
  public static final int MAX_FONT_SIZE = 40;
  public static final int MIN_LOCK_MINUTES = 1;
  public static final int MAX_LOCK_MINUTES = 480;

  public static final int MIN_TRANSFERS = 1;
  /**
   * Servers usually allow ten channels for each connection: a terminal and the list of files use two.
   */
  public static final int MAX_TRANSFERS = 8;
  /**
   * Leaves more channels for other terminals.
   */
  public static final int DEFAULT_TRANSFERS = 6;

  /**
   * The default preferences, with the commands of Tessilla only: see {@link #defaults()}.
   */
  public static final Settings DEFAULT = new Settings("", 14, 15, true, Theme.SYSTEM, defaultShortcuts());

  /**
   * The default preferences, with the shortcuts of the commands registered until now, also by plugins.
   */
  public static Settings defaults() {
    return DEFAULT.withShortcuts(defaultShortcuts());
  }

  /**
   * Preferences with the default colors, number of files, language, confirmation, editors and
   * title bar.
   */
  public Settings(String fontFamily, int fontSize, int lockMinutes, boolean restoreLayout,
                  Theme theme, Map<Command, Shortcut> shortcuts) {
    this(fontFamily, fontSize, lockMinutes, restoreLayout, theme, ColorSettings.DEFAULT, shortcuts,
        DEFAULT_TRANSFERS, Language.SYSTEM, true, EditorSettings.DEFAULT, true, true, true);
  }

  public Settings {
    Objects.requireNonNull(theme);
    Objects.requireNonNull(colors);
    Objects.requireNonNull(language);
    Objects.requireNonNull(editors);
    fontFamily = fontFamily.strip();
    if (fontSize < MIN_FONT_SIZE || fontSize > MAX_FONT_SIZE) {
      throw new IllegalArgumentException(
          tr("settings.fontSizeRange", MIN_FONT_SIZE, MAX_FONT_SIZE));
    }
    if (lockMinutes < MIN_LOCK_MINUTES || lockMinutes > MAX_LOCK_MINUTES) {
      throw new IllegalArgumentException(tr("settings.lockRange", MIN_LOCK_MINUTES, MAX_LOCK_MINUTES));
    }
    if (transfers < MIN_TRANSFERS || transfers > MAX_TRANSFERS) {
      throw new IllegalArgumentException(tr("settings.transfersRange", MIN_TRANSFERS, MAX_TRANSFERS));
    }
    var sorted = new TreeMap<Command, Shortcut>();
    sorted.putAll(shortcuts);
    shortcuts = Collections.unmodifiableMap(sorted);
    var owners = new HashMap<Shortcut, Command>();
    shortcuts.forEach((command, shortcut) -> {
      var other = owners.put(shortcut, command);
      if (other != null) {
        throw new IllegalArgumentException(tr("settings.sharedShortcut", shortcut.label(), other.label(),
            command.label()));
      }
    });
  }

  public Settings withColors(ColorSettings newColors) {
    return new Settings(fontFamily, fontSize, lockMinutes, restoreLayout, theme, newColors, shortcuts, transfers,
        language, confirmClose, editors, checkUpdates, nativeWindow, desktopNotices);
  }

  public Settings withTransfers(int newTransfers) {
    return new Settings(fontFamily, fontSize, lockMinutes, restoreLayout, theme, colors, shortcuts, newTransfers,
        language, confirmClose, editors, checkUpdates, nativeWindow, desktopNotices);
  }

  public Settings withLanguage(Language newLanguage) {
    return new Settings(fontFamily, fontSize, lockMinutes, restoreLayout, theme, colors, shortcuts, transfers,
        newLanguage, confirmClose, editors, checkUpdates, nativeWindow, desktopNotices);
  }

  public Settings withEditors(EditorSettings newEditors) {
    return new Settings(fontFamily, fontSize, lockMinutes, restoreLayout, theme, colors, shortcuts, transfers,
        language, confirmClose, newEditors, checkUpdates, nativeWindow, desktopNotices);
  }

  public Settings withShortcuts(Map<Command, Shortcut> newShortcuts) {
    return new Settings(fontFamily, fontSize, lockMinutes, restoreLayout, theme, colors, newShortcuts, transfers,
        language, confirmClose, editors, checkUpdates, nativeWindow, desktopNotices);
  }

  public Settings withConfirmClose(boolean newConfirmClose) {
    return new Settings(fontFamily, fontSize, lockMinutes, restoreLayout, theme, colors, shortcuts, transfers,
        language, newConfirmClose, editors, checkUpdates, nativeWindow, desktopNotices);
  }

  public Settings withCheckUpdates(boolean newCheckUpdates) {
    return new Settings(fontFamily, fontSize, lockMinutes, restoreLayout, theme, colors, shortcuts, transfers,
        language, confirmClose, editors, newCheckUpdates, nativeWindow, desktopNotices);
  }

  /**
   * Whether the windows of the terminals have the title bar of the system. Without it, the bar of
   * the tabs takes its place, with the buttons of the window. Only windows opened from then on.
   */
  public Settings withNativeWindow(boolean newNativeWindow) {
    return new Settings(fontFamily, fontSize, lockMinutes, restoreLayout, theme, colors, shortcuts, transfers,
        language, confirmClose, editors, checkUpdates, newNativeWindow, desktopNotices);
  }

  public Settings withDesktopNotices(boolean newDesktopNotices) {
    return new Settings(fontFamily, fontSize, lockMinutes, restoreLayout, theme, colors, shortcuts, transfers,
        language, confirmClose, editors, checkUpdates, nativeWindow, newDesktopNotices);
  }

  public static Map<Command, Shortcut> defaultShortcuts() {
    var shortcuts = new TreeMap<Command, Shortcut>();
    for (var command : Command.values()) {
      if (command.defaultShortcut() != null) {
        shortcuts.put(command, command.defaultShortcut());
      }
    }
    return shortcuts;
  }
}
