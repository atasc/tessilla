package app.tessera.settings;

/** Something the user can do with a shortcut. The names are saved in files: do not change them. */
public enum Command {
    NEW_TAB("Nuovo tab", "Ctrl+Shift+T"),
    CLOSE_PANE("Chiudi pannello", "Ctrl+Shift+W"),
    SPLIT_RIGHT("Dividi a destra", "Ctrl+Shift+E"),
    SPLIT_BELOW("Dividi sotto", "Ctrl+Shift+O"),
    MAXIMIZE("Ingrandisci o ripristina", "Ctrl+Shift+M"),
    FILE_MANAGER("Gestore file locale e remoto", "Ctrl+Shift+D"),
    COPY("Copia", "Ctrl+Shift+C"),
    PASTE("Incolla", "Ctrl+Shift+V"),
    NEW_WINDOW("Nuova finestra", "Ctrl+Shift+I"),
    MOVE_TO_NEW_WINDOW("Sposta il pannello in una nuova finestra", "Ctrl+Shift+J"),
    MOVE_TO_NEW_TAB("Sposta il pannello in un nuovo tab", "Ctrl+Shift+N"),
    RENAME_TAB("Rinomina il tab", "Ctrl+Shift+R"),
    PREVIOUS_TAB("Tab precedente", "Ctrl+PAGE_UP"),
    NEXT_TAB("Tab successivo", "Ctrl+PAGE_DOWN"),
    MOVE_TAB_LEFT("Sposta il tab a sinistra", "Ctrl+Shift+PAGE_UP"),
    MOVE_TAB_RIGHT("Sposta il tab a destra", "Ctrl+Shift+PAGE_DOWN"),
    FOCUS_LEFT("Vai al pannello a sinistra", "Alt+LEFT"),
    FOCUS_RIGHT("Vai al pannello a destra", "Alt+RIGHT"),
    FOCUS_UP("Vai al pannello sopra", "Alt+UP"),
    FOCUS_DOWN("Vai al pannello sotto", "Alt+DOWN"),
    SWAP_LEFT("Scambia con il pannello a sinistra", "Alt+Shift+LEFT"),
    SWAP_RIGHT("Scambia con il pannello a destra", "Alt+Shift+RIGHT"),
    SWAP_UP("Scambia con il pannello sopra", "Alt+Shift+UP"),
    SWAP_DOWN("Scambia con il pannello sotto", "Alt+Shift+DOWN"),
    FILES("File remoti", "Ctrl+Shift+S"),
    FORWARDS("Porte inoltrate", "Ctrl+Shift+G"),
    HOSTS("Connessioni", "Ctrl+Shift+H"),
    CREDENTIALS("Credenziali", "Ctrl+Shift+K"),
    LOCK_VAULT("Blocca vault", "Ctrl+Shift+L"),
    SETTINGS("Impostazioni", "Ctrl+Shift+P"),
    QUIT("Esci da Tessera", "Ctrl+Shift+Q");

    private final String label;
    private final Shortcut defaultShortcut;

    Command(String label, String defaultShortcut) {
        this.label = label;
        this.defaultShortcut = Shortcut.parse(defaultShortcut);
    }

    public String label() {
        return label;
    }

    public Shortcut defaultShortcut() {
        return defaultShortcut;
    }
}
