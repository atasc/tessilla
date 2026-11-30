package app.tessera.ui;

import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.javafx.FontIcon;

/** Font Awesome icons. Their colors and sizes are in the style sheets. */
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
        button.setTooltip(new Tooltip(text));
        button.setAccessibleText(text);
        button.setMinWidth(Button.USE_PREF_SIZE);
        button.getStyleClass().add("icon-button");
        button.setOnAction(_ -> action.run());
        return button;
    }
}
