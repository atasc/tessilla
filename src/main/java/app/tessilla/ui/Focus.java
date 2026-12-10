package app.tessilla.ui;

import javafx.scene.Node;

/** Finds where the keyboard goes inside a window, even while another window is active. */
final class Focus {

    private Focus() {
    }

    /**
     * Whether the scene sends its keys to {@code ancestor} or to a node inside it. Unlike
     * {@link Node#isFocusWithin()}, it stays true when the user switches to another window.
     */
    static boolean isInside(Node ancestor) {
        var scene = ancestor.getScene();
        for (Node node = scene == null ? null : scene.getFocusOwner(); node != null; node = node.getParent()) {
            if (node == ancestor) {
                return true;
            }
        }
        return false;
    }
}
