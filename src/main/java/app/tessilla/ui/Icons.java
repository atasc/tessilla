package app.tessilla.ui;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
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

    /** Two icons side by side. The second one, smaller, says what is done with the first. */
    static Node icons(Ikon ikon, Ikon badge) {
        var both = new HBox(2, icon(ikon), icon(badge, "icon-badge"));
        both.setAlignment(Pos.CENTER);
        return both;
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
