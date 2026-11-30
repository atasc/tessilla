package app.tessera.terminal;

import app.tessera.testing.Contrast;
import javafx.scene.paint.Color;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class AppearanceTest {

    @Test
    void everyColorIsReadableOnTheLightBackground() {
        var theme = Appearance.defaults().light();
        for (Color color : theme.palette()) {
            assertTrue(Contrast.between(color, theme.background()) >= Contrast.READABLE, color.toString());
        }
        assertTrue(Contrast.between(theme.selectionText(), theme.selectionColor()) >= Contrast.READABLE);
    }
}
