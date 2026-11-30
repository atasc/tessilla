package app.tessera.terminal;

import io.github.vlaaad.ghosttyfx.TerminalTheme;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.Text;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** Font and colors of a terminal. */
public record Appearance(Font font, TerminalTheme theme) {

    private static final double DEFAULT_FONT_SIZE = 14;
    private static final double WIDTH_TOLERANCE = 0.01;
    private static final List<String> PREFERRED_FONTS =
            List.of("JetBrains Mono", "DejaVu Sans Mono", "Liberation Mono");

    public static Appearance defaults() {
        return of("", DEFAULT_FONT_SIZE);
    }

    /** Uses the given font if it is installed, or else one of the preferred ones. */
    public static Appearance of(String family, double size) {
        var installed = Set.copyOf(Font.getFamilies());
        var chosen = Stream.concat(Stream.of(family), PREFERRED_FONTS.stream())
                .filter(installed::contains)
                .findFirst()
                .orElse("Monospaced");
        return new Appearance(Font.font(chosen, size), slateTheme());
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

    /** Tessera's own dark theme. */
    private static TerminalTheme slateTheme() {
        var base = TerminalTheme.defaults();
        var background = Color.web("#14181f");
        var foreground = Color.web("#d5dbe5");
        var palette = Stream.of(
                "#232a35", "#e5707a", "#7fc98f", "#e0b568", "#6ea8e8", "#b891e0", "#5fc4c0", "#c3cad6",
                "#566173", "#f28c95", "#9bdcaa", "#f0cb85", "#8fc0f5", "#ceadf0", "#82dad6", "#f2f5fa"
        ).map(Color::web).toList();
        return new TerminalTheme(
                background, foreground, palette,
                Color.web("#f0cb85"), background,
                Color.web("#34455e"), foreground,
                base.faintOpacity(), base.scrollbarColor(), base.scrollbarActiveColor(),
                base.searchMatchColor(), base.searchMatchBorderColor(),
                base.searchCurrentMatchColor(), base.searchCurrentMatchBorderColor());
    }
}
