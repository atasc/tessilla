package app.tessera.testing;

import app.tessera.settings.Theme;
import javafx.scene.Node;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.paint.Color;
import javafx.stage.Window;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checks on open context menus. */
public final class Menus {

    private Menus() {
    }

    /** Asks for the context menu of a node, as a right click does. */
    public static void request(IsolatedInput input, Node node) {
        var point = node.localToScreen(5, 5);
        var scene = node.localToScene(5, 5);
        input.send(node, new ContextMenuEvent(ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                scene.getX(), scene.getY(), point.getX(), point.getY(), false, null));
    }

    /** Opens a menu, saves its picture, checks its background and the contrast of its items, closes it. */
    public static void assertReadable(Runnable open, Theme theme, String picture) throws Exception {
        var name = picture + "-" + theme;
        Fx.call(() -> {
            open.run();
            var menu = Window.getWindows().stream().filter(ContextMenu.class::isInstance)
                    .map(ContextMenu.class::cast).findFirst()
                    .orElseThrow(() -> new AssertionError("No open menu: " + name));
            try {
                var root = menu.getSkin().getNode();
                root.applyCss();
                var image = root.snapshot(null, null);
                Fx.save(image, name);
                var labels = root.lookupAll(".menu-item > .label").stream()
                        .filter(Label.class::isInstance).map(Label.class::cast)
                        .filter(label -> !label.getText().isEmpty())
                        .toList();
                assertFalse(labels.isEmpty(), name);
                var origin = root.getBoundsInParent();
                for (var label : labels) {
                    // Just inside the item, where there is no text.
                    var corner = root.localToParent(root.sceneToLocal(label.getParent().localToScene(3, 3)));
                    var behind = image.getPixelReader().getColor(
                            (int) (corner.getX() - origin.getMinX()), (int) (corner.getY() - origin.getMinY()));
                    assertEquals(theme == Theme.DARK, behind.getBrightness() < 0.5, name + ": " + behind);
                    var text = (Color) label.getTextFill();
                    assertTrue(Contrast.between(text, behind) >= Contrast.READABLE,
                            name + ": " + label.getText() + " is " + text + " on " + behind);
                }
                return null;
            } finally {
                menu.hide();
            }
        });
    }
}
