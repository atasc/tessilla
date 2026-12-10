package app.tessilla.settings;

import static app.tessilla.i18n.Texts.tr;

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
