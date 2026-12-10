package app.tessilla.ui;

import app.tessilla.settings.ColorSettings;
import app.tessilla.settings.Settings;
import app.tessilla.settings.Theme;
import app.tessilla.terminal.ColorSchemes;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.WeakChangeListener;
import javafx.scene.Scene;
import javafx.scene.paint.Color;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Applies the chosen theme to every window, also while it is open. Dialogs need it too: they get the
 * style sheets of their owner, but not its color scheme. Use on the JavaFX thread only.
 *
 * <p>The highlighted item of the menus has the colors of the terminals, when they stand out enough
 * from the menu.
 */
public final class Themes {

    private static final String STYLES = Themes.class.getResource("theme.css").toExternalForm();
    /** Keeps the listener of a scene as long as the scene. */
    private static final String MENU_LISTENER = "tessilla.menuStyles";
    /** Background of the menus, from theme.css. */
    private static final Color LIGHT_MENU = Color.WHITE;
    private static final Color DARK_MENU = Color.web("#1b212b");
    /** Below this, the highlighted item would be hard to tell from the others. */
    static final double MIN_CONTRAST = 1.6;

    private final ObjectProperty<Theme> theme = new SimpleObjectProperty<>(Theme.SYSTEM);
    private final ObjectProperty<ColorSettings> colors = new SimpleObjectProperty<>(Settings.DEFAULT.colors());
    /** Null until the first window, because the theme of the system is known only on the JavaFX thread. */
    private final StringProperty menuStyles = new SimpleStringProperty();

    public Theme get() {
        return theme.get();
    }

    public void set(Theme chosen) {
        theme.set(chosen);
    }

    /** Uses the colors of the terminals for the highlighted item of the menus. */
    public void setColors(ColorSettings chosen) {
        colors.set(chosen);
    }

    /** Whether the windows show the dark theme. */
    private boolean isDark() {
        return theme.get() == Theme.DARK
                || theme.get() == Theme.SYSTEM && Platform.getPreferences().getColorScheme() == ColorScheme.DARK;
    }

    /** The style sheet with the colors of the menus. */
    String menuStyles() {
        return menuStyles.get();
    }

    public Scene install(Scene scene) {
        if (menuStyles.get() == null) {
            Runnable update = () -> menuStyles.set(menuStyles(colors.get(), isDark()));
            theme.subscribe(update);
            colors.subscribe(update);
            Platform.getPreferences().colorSchemeProperty().subscribe(update);
            update.run();
        }
        var sheets = scene.getStylesheets();
        if (!sheets.contains(STYLES)) {
            sheets.add(STYLES);
        }
        if (!scene.getProperties().containsKey(MENU_LISTENER)) {
            sheets.add(menuStyles.get());
            ChangeListener<String> update = (_, before, now) -> {
                int index = sheets.indexOf(before);
                if (index >= 0) {
                    sheets.set(index, now);
                } else {
                    sheets.add(now);
                }
            };
            // The scene keeps its listener; a closed window does not stay in memory because of it.
            scene.getProperties().put(MENU_LISTENER, update);
            menuStyles.addListener(new WeakChangeListener<>(update));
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

    /**
     * The colors of the highlighted item in the theme that is shown. A media query cannot choose them:
     * in the windows of the menus, JavaFX does not apply it according to the theme.
     */
    static String menuStyles(ColorSettings colors, boolean dark) {
        var terminal = colors.scheme(dark) == null ? ColorSchemes.tessilla(dark) : colors.scheme(dark);
        boolean standsOut = contrast(Color.web(terminal.background()), dark ? DARK_MENU : LIGHT_MENU) >= MIN_CONTRAST;
        var css = standsOut ? """
                .context-menu .menu-item:focused {
                    -fx-background: %1$s;
                    -fx-background-color: %1$s;
                }
                .context-menu .menu-item:focused > .label {
                    -fx-text-fill: %2$s;
                }
                .context-menu .menu-item:focused > .right-container > .arrow,
                .context-menu .check-menu-item:focused:checked > .left-container > .check,
                .context-menu .radio-menu-item:focused:checked > .left-container > .radio {
                    -fx-background-color: %2$s;
                }
                """.formatted(terminal.background(), terminal.foreground())
                : "/* The colors of the terminal would not stand out: the menus keep the usual ones. */\n";
        return "data:text/css;base64," + Base64.getEncoder().encodeToString(css.getBytes(StandardCharsets.UTF_8));
    }

    /** Contrast ratio of two colors, from 1 to 21, as in WCAG. */
    static double contrast(Color first, Color second) {
        double a = luminance(first);
        double b = luminance(second);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private static double luminance(Color color) {
        return 0.2126 * linear(color.getRed()) + 0.7152 * linear(color.getGreen()) + 0.0722 * linear(color.getBlue());
    }

    private static double linear(double channel) {
        return channel <= 0.03928 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
    }
}
