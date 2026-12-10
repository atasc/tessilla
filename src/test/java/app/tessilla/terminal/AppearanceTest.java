package app.tessilla.terminal;

import app.tessilla.settings.ColorSettings;
import app.tessilla.testing.Contrast;
import io.github.vlaaad.ghosttyfx.TerminalTheme;
import javafx.scene.paint.Color;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppearanceTest {

    @Test
    void usesTheChosenSchemeOnlyForItsTheme() {
        assertEquals(191, ColorSchemes.community().size());
        for (var scheme : ColorSchemes.community()) {
            var colors = ColorSettings.DEFAULT.withScheme(true, scheme);
            var dark = Appearance.of("", 14, colors).dark();
            assertEquals(Color.web(scheme.background()), dark.background(), scheme.name());
            assertEquals(Color.web(scheme.foreground()), dark.foreground(), scheme.name());
            assertEquals(Color.web(scheme.cursor()), dark.cursorColor(), scheme.name());
            assertEquals(scheme.colors().stream().map(Color::web).toList(), dark.palette(), scheme.name());
            assertEquals(Appearance.defaults().light(), Appearance.of("", 14, colors).light());
        }
        var generated = Appearance.of("", 14, ColorSettings.DEFAULT.withPalette(true, false));
        assertEquals(256, generated.dark().palette().size());
        assertEquals(256, generated.light().palette().size());
    }

    /** The dark scheme of Tessilla did not change when the other ones were added. */
    @Test
    void theDefaultDarkSchemeKeepsTheStandardColors() {
        var base = TerminalTheme.defaults();
        var dark = Appearance.defaults().dark();
        assertEquals(Color.web("#34455e"), dark.selectionColor());
        assertEquals(base.scrollbarColor(), dark.scrollbarColor());
        assertEquals(base.searchMatchColor(), dark.searchMatchColor());
        assertEquals(base.searchCurrentMatchBorderColor(), dark.searchCurrentMatchBorderColor());
    }

    /** A host can use the same scheme in both themes, also one of those of Tessilla. */
    @Test
    void aSchemeLooksTheSameInBothThemes() {
        var appearance = Appearance.defaults();
        var dark = appearance.withColors(ColorSettings.DEFAULT.withScheme(ColorSchemes.TESSILLA_DARK));
        assertEquals(appearance.dark(), dark.dark());
        assertEquals(appearance.dark(), dark.light());
        var light = appearance.withColors(ColorSettings.DEFAULT.withScheme(ColorSchemes.TESSILLA_LIGHT));
        assertEquals(appearance.light(), light.dark());
        assertEquals(appearance.light(), light.light());
        assertEquals(appearance.font(), light.font());
    }

    @Test
    void everyColorIsReadableOnTheLightBackground() {
        var theme = Appearance.defaults().light();
        for (Color color : theme.palette()) {
            assertTrue(Contrast.between(color, theme.background()) >= Contrast.READABLE, color.toString());
        }
        assertTrue(Contrast.between(theme.selectionText(), theme.selectionColor()) >= Contrast.READABLE);
    }
}
