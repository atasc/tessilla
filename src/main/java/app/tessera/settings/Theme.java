package app.tessera.settings;

import static app.tessera.i18n.Texts.tr;

/** Colors chosen by the user. */
public enum Theme {
    SYSTEM("theme.system"),
    LIGHT("theme.light"),
    DARK("theme.dark");

    private final String key;

    Theme(String key) {
        this.key = key;
    }

    public String label() {
        return tr(key);
    }
}
