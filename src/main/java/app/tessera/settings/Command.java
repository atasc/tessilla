package app.tessera.settings;

import static app.tessera.i18n.Texts.tr;

/** Something the user can do with a shortcut. The names are saved in files: do not change them. */
public enum Command {
    NEW_TAB("command.newTab", "Ctrl+Shift+T"),
    CLOSE_PANE("command.closePane", "Ctrl+Shift+W"),
    SPLIT_RIGHT("command.splitRight", "Ctrl+Shift+E"),
    SPLIT_BELOW("command.splitBelow", "Ctrl+Shift+O"),
    MAXIMIZE("command.maximize", "Ctrl+Shift+M"),
    FILE_MANAGER("command.fileManager", "Ctrl+Shift+D"),
    COPY("command.copy", "Ctrl+Shift+C"),
    PASTE("command.paste", "Ctrl+Shift+V"),
    RUN_ON_ALL("command.runOnAll", "Ctrl+Shift+X"),
    NEW_WINDOW("command.newWindow", "Ctrl+Shift+I"),
    MOVE_TO_NEW_WINDOW("command.moveToNewWindow", "Ctrl+Shift+J"),
    MOVE_TO_NEW_TAB("command.moveToNewTab", "Ctrl+Shift+N"),
    RENAME_TAB("command.renameTab", "Ctrl+Shift+R"),
    PREVIOUS_TAB("command.previousTab", "Ctrl+PAGE_UP"),
    NEXT_TAB("command.nextTab", "Ctrl+PAGE_DOWN"),
    MOVE_TAB_LEFT("command.moveTabLeft", "Ctrl+Shift+PAGE_UP"),
    MOVE_TAB_RIGHT("command.moveTabRight", "Ctrl+Shift+PAGE_DOWN"),
    FOCUS_LEFT("command.focusLeft", "Alt+LEFT"),
    FOCUS_RIGHT("command.focusRight", "Alt+RIGHT"),
    FOCUS_UP("command.focusUp", "Alt+UP"),
    FOCUS_DOWN("command.focusDown", "Alt+DOWN"),
    SWAP_LEFT("command.swapLeft", "Alt+Shift+LEFT"),
    SWAP_RIGHT("command.swapRight", "Alt+Shift+RIGHT"),
    SWAP_UP("command.swapUp", "Alt+Shift+UP"),
    SWAP_DOWN("command.swapDown", "Alt+Shift+DOWN"),
    FILES("command.files", "Ctrl+Shift+S"),
    FORWARDS("command.forwards", "Ctrl+Shift+G"),
    HOSTS("command.hosts", "Ctrl+Shift+H"),
    CREDENTIALS("command.credentials", "Ctrl+Shift+K"),
    LOCK_VAULT("command.lockVault", "Ctrl+Shift+L"),
    CLAUDE("command.claude", "Ctrl+Shift+B"),
    SETTINGS("command.settings", "Ctrl+Shift+P"),
    QUIT("command.quit", "Ctrl+Shift+Q");

    private final String key;
    private final Shortcut defaultShortcut;

    Command(String key, String defaultShortcut) {
        this.key = key;
        this.defaultShortcut = Shortcut.parse(defaultShortcut);
    }

    public String label() {
        return tr(key);
    }

    public Shortcut defaultShortcut() {
        return defaultShortcut;
    }
}
