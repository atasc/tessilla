package app.tessera.settings;

/** Colors chosen by the user. */
public enum Theme {
    SYSTEM("Sistema"),
    LIGHT("Chiaro"),
    DARK("Scuro");

    private final String label;

    Theme(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
