package app.tessilla.terminal;

import app.tessilla.settings.TerminalColors;
import javafx.scene.paint.Color;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtendedPaletteTest {

    @Test
    void keepsTheBasicColorsAndPutsThemAtTheCorners() {
        var scheme = ColorSchemes.TESSILLA_DARK;
        var palette = palette(scheme, false);
        assertEquals(256, palette.size());
        assertEquals(scheme.colors().stream().map(Color::web).toList(), palette.subList(0, 16));
        assertClose(scheme.background(), palette.get(16));
        assertClose(scheme.colors().get(4), palette.get(16 + 5));
        assertClose(scheme.colors().get(2), palette.get(16 + 30));
        assertClose(scheme.colors().get(1), palette.get(16 + 180));
        assertClose(scheme.colors().get(3), palette.get(16 + 210));
        assertClose(scheme.colors().get(5), palette.get(16 + 185));
        assertClose(scheme.colors().get(6), palette.get(16 + 35));
        assertClose(scheme.foreground(), palette.get(231));
        for (int i = 233; i < 256; i++) {
            assertTrue(palette.get(i).getBrightness() >= palette.get(i - 1).getBrightness(), "gray " + i);
        }
    }

    @Test
    void lightSchemesGoFromDarkToLightUnlessHarmonious() {
        var scheme = ColorSchemes.TESSILLA_LIGHT;
        assertClose(scheme.foreground(), palette(scheme, false).get(16));
        assertClose(scheme.background(), palette(scheme, false).get(231));
        assertClose(scheme.background(), palette(scheme, true).get(16));
        assertClose(scheme.foreground(), palette(scheme, true).get(231));
        assertEquals(palette(ColorSchemes.TESSILLA_DARK, false), palette(ColorSchemes.TESSILLA_DARK, true));
    }

    private static List<Color> palette(TerminalColors scheme, boolean harmonious) {
        return ExtendedPalette.of(scheme.colors().stream().map(Color::web).toList(),
                Color.web(scheme.background()), Color.web(scheme.foreground()), harmonious);
    }

    private static void assertClose(String expected, Color actual) {
        var color = Color.web(expected);
        assertEquals(color.getRed(), actual.getRed(), 0.003, expected);
        assertEquals(color.getGreen(), actual.getGreen(), 0.003, expected);
        assertEquals(color.getBlue(), actual.getBlue(), 0.003, expected);
    }
}
