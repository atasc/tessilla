package app.tessera.ui;

import app.tessera.testing.Fx;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(40)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class FormsTest {

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    /**
     * JavaFX takes a tooltip away after five seconds and does not bring it back until the pointer
     * leaves and returns. That is enough to glance at a label and not enough to read a sentence,
     * so every tooltip of Tessera is made by {@link Forms#tip}, which gives it a minute.
     */
    @Test
    void everyTooltipStaysLongEnoughToBeRead() throws Exception {
        var tooltip = Fx.get(() -> Forms.tip("Un suggerimento"));
        assertEquals(60, Fx.get(() -> tooltip.getShowDuration().toSeconds()));

        // The ones made elsewhere go through it too, so they last as long.
        var button = Fx.get(() -> Icons.button(FontAwesomeSolid.STAR, "star", "Preferito", () -> { }));
        assertEquals(60, Fx.get(() -> ((Button) button).getTooltip().getShowDuration().toSeconds()));
    }

    @Test
    void theHelpWrapsAndSaysWhatItExplainsToScreenReaders() throws Exception {
        var help = Fx.get(() -> Forms.help("Solo con SCP"));
        assertEquals("Solo con SCP", Fx.get(help::getAccessibleText));
        assertTrue(Fx.get(() -> !help.isFocusTraversable()), "it is not a stop of the keyboard");
        var tooltip = Fx.get(() -> (Tooltip) help.getProperties().values().stream()
                .filter(Tooltip.class::isInstance).findFirst().orElseThrow());
        assertTrue(Fx.get(tooltip::isWrapText), "a paragraph must go over more lines");
        assertEquals(60, Fx.get(() -> tooltip.getShowDuration().toSeconds()));
    }
}
