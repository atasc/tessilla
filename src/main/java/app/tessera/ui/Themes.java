package app.tessera.ui;

import app.tessera.settings.Theme;
import javafx.application.ColorScheme;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.Scene;

/**
 * Applies the chosen theme to every window, also while it is open. Dialogs need it too: they get the
 * style sheets of their owner, but not its color scheme. Use on the JavaFX thread only.
 */
public final class Themes {

    private static final String STYLES = Themes.class.getResource("theme.css").toExternalForm();

    private final ObjectProperty<Theme> theme = new SimpleObjectProperty<>(Theme.SYSTEM);

    public Theme get() {
        return theme.get();
    }

    public void set(Theme chosen) {
        theme.set(chosen);
    }

    public Scene install(Scene scene) {
        if (!scene.getStylesheets().contains(STYLES)) {
            scene.getStylesheets().add(STYLES);
        }
        scene.getPreferences().colorSchemeProperty().bind(theme.map(Themes::colorScheme));
        return scene;
    }

    /** Without a value, JavaFX follows the system, even when it changes. */
    private static ColorScheme colorScheme(Theme theme) {
        return switch (theme) {
            case SYSTEM -> null;
            case LIGHT -> ColorScheme.LIGHT;
            case DARK -> ColorScheme.DARK;
        };
    }
}
