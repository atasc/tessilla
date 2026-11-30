package app.tessera.terminal;

import io.github.vlaaad.ghosttyfx.TerminalTheme;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** Font and colors of a terminal. */
public record Appearance(Font font, TerminalTheme theme) {

    private static final double DEFAULT_FONT_SIZE = 14;
    private static final List<String> PREFERRED_FONTS =
            List.of("JetBrains Mono", "DejaVu Sans Mono", "Liberation Mono");

    public static Appearance defaults() {
        var installed = Set.copyOf(Font.getFamilies());
        var family = PREFERRED_FONTS.stream().filter(installed::contains).findFirst().orElse("Monospaced");
        return new Appearance(Font.font(family, DEFAULT_FONT_SIZE), slateTheme());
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
