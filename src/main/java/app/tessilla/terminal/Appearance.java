package app.tessilla.terminal;

import app.tessilla.settings.ColorSettings;
import io.github.vlaaad.ghosttyfx.TerminalTheme;
import javafx.application.ColorScheme;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.Text;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** Font of a terminal, and its colors in the light and dark themes. */
public record Appearance(Font font, TerminalTheme light, TerminalTheme dark) {

    private static final double DEFAULT_FONT_SIZE = 14;
    /** How much of the text color there is in the background of the selected text. */
    private static final double SELECTION = 0.25;
    private static final double WIDTH_TOLERANCE = 0.01;
    private static final List<String> PREFERRED_FONTS =
            List.of("JetBrains Mono", "DejaVu Sans Mono", "Liberation Mono");

    public static Appearance defaults() {
        return of("", DEFAULT_FONT_SIZE, ColorSettings.DEFAULT);
    }

    /** Uses the given font if it is installed, or else one of the preferred ones. */
    public static Appearance of(String family, double size, ColorSettings colors) {
        var installed = Set.copyOf(Font.getFamilies());
        var chosen = Stream.concat(Stream.of(family), PREFERRED_FONTS.stream())
                .filter(installed::contains)
                .findFirst()
                .orElse("Monospaced");
        return new Appearance(Font.font(chosen, size), terminalTheme(colors, false), terminalTheme(colors, true));
    }

    /** The same font with other colors. */
    public Appearance withColors(ColorSettings colors) {
        return new Appearance(font, terminalTheme(colors, false), terminalTheme(colors, true));
    }

    /** Installed fonts whose characters all have the same width, as terminals need. */
    public static List<String> fixedWidthFonts() {
        return Font.getFamilies().stream().filter(Appearance::isFixedWidth).toList();
    }

    private static boolean isFixedWidth(String family) {
        double narrow = width(family, "iiiiiiiiii");
        return narrow > 0 && Math.abs(narrow - width(family, "WWWWWWWWWW")) < WIDTH_TOLERANCE
                && Math.abs(narrow - width(family, "mmmmm.....")) < WIDTH_TOLERANCE;
    }

    private static double width(String family, String text) {
        var node = new Text(text);
        node.setFont(Font.font(family, DEFAULT_FONT_SIZE));
        return node.getLayoutBounds().getWidth();
    }

    public TerminalTheme theme(ColorScheme scheme) {
        return scheme == ColorScheme.DARK ? dark : light;
    }

    private static TerminalTheme terminalTheme(ColorSettings settings, boolean dark) {
        var chosen = settings.scheme(dark);
        var scheme = chosen == null ? ColorSchemes.tessilla(dark) : chosen;
        var background = Color.web(scheme.background());
        var foreground = Color.web(scheme.foreground());
        var cursor = Color.web(scheme.cursor());
        var basic = scheme.colors().stream().map(Color::web).toList();
        // The dark scheme of Tessilla uses some of the standard colors. A host can use it in the light
        // theme too, and the other way round.
        boolean standard = scheme.equals(ColorSchemes.TESSILLA_DARK);
        // The schemes do not include the other colors.
        var selection = standard ? Color.web("#34455e")
                : scheme.equals(ColorSchemes.TESSILLA_LIGHT) ? Color.web("#c5dcf7")
                : background.interpolate(foreground, SELECTION);
        var base = TerminalTheme.defaults();
        return new TerminalTheme(
                background, foreground,
                settings.generate()
                        ? ExtendedPalette.of(basic, background, foreground, settings.harmonious()) : basic,
                cursor, background,
                selection, foreground,
                base.faintOpacity(),
                standard ? base.scrollbarColor() : withOpacity(foreground, 0.35),
                standard ? base.scrollbarActiveColor() : withOpacity(foreground, 0.55),
                standard ? base.searchMatchColor() : withOpacity(cursor, 0.18),
                standard ? base.searchMatchBorderColor() : cursor,
                standard ? base.searchCurrentMatchColor() : withOpacity(cursor, 0.35),
                standard ? base.searchCurrentMatchBorderColor() : cursor);
    }

    private static Color withOpacity(Color color, double opacity) {
        return color.deriveColor(0, 1, 1, opacity);
    }
}
