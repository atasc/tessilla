package app.tessilla.ui;

import javafx.scene.control.ButtonBase;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.StackPane;

/**
 * Holds a button that only shows an icon, so its tooltip also appears while it is disabled. By
 * itself, a disabled button shows no tooltip and keeps the mouse events from what contains it. Here it
 * lets them through. Hidden with the button.
 */
final class IconSlot extends StackPane {

    IconSlot(ButtonBase button) {
        super(button);
        var tooltip = new Tooltip();
        tooltip.textProperty().bind(button.accessibleTextProperty());
        button.setTooltip(tooltip);
        button.mouseTransparentProperty().bind(button.disabledProperty());
        Tooltip.install(this, tooltip);
        visibleProperty().bind(button.visibleProperty());
        managedProperty().bind(button.managedProperty());
    }
}
