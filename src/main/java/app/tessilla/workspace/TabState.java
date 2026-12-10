package app.tessilla.workspace;

import app.tessilla.layout.LayoutNode;
import app.tessilla.layout.PaneId;

/**
 * One tab.
 *
 * @param name      name chosen by the user, or an empty string to follow the focused pane
 * @param focused   pane that receives input when the tab is shown
 * @param maximized whether the focused pane temporarily covers the others
 */
public record TabState(TabId id, String name, LayoutNode root, PaneId focused, boolean maximized) {

    public TabState {
        name = name.strip();
        if (!root.contains(focused)) {
            throw new IllegalArgumentException("The focused pane is not in the tab");
        }
    }

    /** The layout to show, which is a single pane while the tab is maximized. */
    public LayoutNode visibleRoot() {
        return maximized ? new LayoutNode.Leaf(focused) : root;
    }

    TabState withName(String newName) {
        return new TabState(id, newName, root, focused, maximized);
    }

    /** Changes the layout and the focus. Structural changes always leave the maximized state. */
    TabState withLayout(LayoutNode newRoot, PaneId newFocused) {
        return new TabState(id, name, newRoot, newFocused, false);
    }

    TabState withRoot(LayoutNode newRoot) {
        return new TabState(id, name, newRoot, focused, maximized);
    }

    TabState withFocus(PaneId pane) {
        return new TabState(id, name, root, pane, maximized && pane.equals(focused));
    }

    TabState withMaximized(boolean value) {
        return new TabState(id, name, root, focused, value && !(root instanceof LayoutNode.Leaf));
    }
}
