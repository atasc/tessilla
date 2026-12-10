package app.tessilla.testing;

import app.tessilla.settings.Theme;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.paint.Color;
import javafx.stage.Window;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checks on open context menus. */
public final class Menus {

    /** JavaFX's own highlight is less contrasted than the rest. */
    private static final double HIGHLIGHTED = 3;

    private Menus() {
    }

    /** Asks for the context menu of a node, as a right click does. */
    public static void request(IsolatedInput input, Node node) {
        var point = node.localToScreen(5, 5);
        var scene = node.localToScene(5, 5);
        input.send(node, new ContextMenuEvent(ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                scene.getX(), scene.getY(), point.getX(), point.getY(), false, null));
    }

    /**
     * Opens a menu and then its submenus, each from its highlighted item as the user does: submenus
     * inherit the styles of that item. Saves their pictures, checks their backgrounds and the
     * contrast of their texts, with and without a highlighted item, and closes them.
     */
    public static void assertReadable(Runnable open, Theme theme, String picture) throws Exception {
        Fx.call(() -> {
            open.run();
            var menu = open().findFirst()
                    .orElseThrow(() -> new AssertionError("No open menu: " + picture));
            try {
                check(menu, theme, picture + "-" + theme);
            } finally {
                menu.hide();
            }
            return null;
        });
    }

    private static void check(ContextMenu menu, Theme theme, String name) throws Exception {
        checkTexts(menu, theme, name);
        var enabled = menu.getItems().stream()
                .filter(item -> !(item instanceof SeparatorMenuItem) && !item.isDisable()).toList();
        if (!enabled.isEmpty()) {
            highlight(enabled.getFirst(), name);
            checkTexts(menu, theme, name + "-highlighted");
        }
        for (var item : enabled) {
            if (item instanceof Menu parent) {
                highlight(parent, name);
                var before = open().toList();
                openSubmenu(parent);
                var submenu = open().filter(shown -> !before.contains(shown)).findFirst()
                        .orElseThrow(() -> new AssertionError("No submenu: " + parent.getText()));
                assertTrue(parent.getStyleableNode().isFocused(), name + ": " + parent.getText());
                check(submenu, theme, name + "-" + parent.getText().replace(' ', '-'));
                parent.hide();
            }
        }
    }

    /** Opens a submenu as the mouse does. Its menu must be open. */
    public static void openSubmenu(Menu menu) {
        Event.fireEvent(menu.getStyleableNode(), new MouseEvent(MouseEvent.MOUSE_ENTERED, 3, 3, 3, 3,
                MouseButton.NONE, 0, false, false, false, false, false, false, false,
                false, false, true, null));
    }

    public static Stream<ContextMenu> open() {
        return Window.getWindows().stream().filter(ContextMenu.class::isInstance).map(ContextMenu.class::cast);
    }

    private static void highlight(MenuItem item, String name) {
        item.getStyleableNode().requestFocus();
        assertTrue(item.getStyleableNode().isFocused(), name + ": " + item.getText() + " is not highlighted");
    }

    private static void checkTexts(ContextMenu menu, Theme theme, String name) throws Exception {
        var root = menu.getSkin().getNode();
        root.applyCss();
        var image = root.snapshot(null, null);
        Fx.save(image, name);
        var origin = root.getBoundsInParent();
        int checked = 0;
        for (var item : root.lookupAll(".menu-item")) {
            // Just inside the item, where there is no text.
            var corner = root.localToParent(root.sceneToLocal(item.localToScene(3, 3)));
            var behind = image.getPixelReader().getColor(
                    (int) (corner.getX() - origin.getMinX()), (int) (corner.getY() - origin.getMinY()));
            if (!item.isFocused()) {
                assertEquals(theme == Theme.DARK, behind.getBrightness() < 0.5, name + ": " + behind);
            }
            // The text of the item and its keys.
            for (var node : item.lookupAll(".label")) {
                if (node instanceof Label label && label.getText() != null && !label.getText().isEmpty()) {
                    var text = (Color) label.getTextFill();
                    assertTrue(Contrast.between(text, behind) >= (item.isFocused() ? HIGHLIGHTED : Contrast.READABLE),
                            name + ": " + label.getText() + " is " + text + " on " + behind);
                    checked++;
                }
            }
        }
        assertTrue(checked > 0, name);
    }
}
