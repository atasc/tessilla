package app.tessilla.assistant;

import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import javafx.util.Duration;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.javafx.FontIcon;

/** Font Awesome icons, styled like those of Tessilla: their colors and sizes are in its style sheets. */
final class Icons {

    private Icons() {
    }

    static FontIcon icon(Ikon ikon, String... styles) {
        var icon = new FontIcon(ikon);
        icon.getStyleClass().addAll(styles);
        return icon;
    }

    /** @param text what the button does, for the tooltip and for screen readers */
    static Button button(Ikon ikon, String id, String text, Runnable action) {
        var button = new Button();
        button.setGraphic(icon(ikon));
        button.setId(id);
        var tooltip = new Tooltip(text);
        // Long enough to be read, as in Tessilla.
        tooltip.setShowDuration(Duration.seconds(60));
        button.setTooltip(tooltip);
        button.setAccessibleText(text);
        button.setMinWidth(Button.USE_PREF_SIZE);
        button.getStyleClass().add("icon-button");
        button.setOnAction(_ -> action.run());
        return button;
    }
}
