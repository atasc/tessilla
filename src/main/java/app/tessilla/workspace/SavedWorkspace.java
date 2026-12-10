package app.tessilla.workspace;

import app.tessilla.layout.Axis;
import app.tessilla.layout.LayoutNode;
import app.tessilla.layout.PaneId;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Arrangement of tabs and panes, without the contents of the terminals.
 *
 * @param selected position of the selected tab
 */
public record SavedWorkspace(List<Tab> tabs, int selected) {

    static final int MAX_PANES = 50;
    private static final int MAX_TEXT = 1_000;

    /** @param focused position of the focused pane, in reading order */
    public record Tab(String name, Node root, int focused) {
    }

    /** Either a pane, with the key of its session, or a split with an axis and its children. */
    public record Node(String session, Axis axis, List<Part> children) {
    }

    public record Part(double weight, Node node) {
    }

    /** Where new IDs come from, and where the session of each pane is recorded. */
    public interface Panes {

        PaneId newPane(String session);

        TabId newTab();
    }

    /** @param session gives the key of the session of a pane */
    public static SavedWorkspace of(Workspace workspace, Function<PaneId, String> session) {
        var tabs = workspace.tabs().stream()
                .map(tab -> new Tab(tab.name(), save(tab.root(), session),
                        tab.root().panes().toList().indexOf(tab.focused())))
                .toList();
        int selected = workspace.selectedTab().map(workspace.tabs()::indexOf).orElse(0);
        return new SavedWorkspace(tabs, selected);
    }

    /** Builds the workspace again. Throws {@link IllegalArgumentException} if the data is not valid. */
    public Workspace restore(Panes panes) {
        try {
            if (tabs.stream().mapToInt(tab -> count(tab.root(), 0)).sum() > MAX_PANES) {
                throw new IllegalArgumentException("Too many panes");
            }
            var restored = new ArrayList<TabState>();
            for (var tab : tabs) {
                var root = restore(tab.root(), panes);
                var focused = root.panes().toList().get(tab.focused());
                restored.add(new TabState(panes.newTab(), checkText(tab.name()), root, focused, false));
            }
            return restored.isEmpty()
                    ? Workspace.EMPTY
                    : new Workspace(restored, Optional.of(restored.get(selected).id()));
        } catch (NullPointerException | IndexOutOfBoundsException e) {
            throw new IllegalArgumentException("Incomplete layout", e);
        }
    }

    private static Node save(LayoutNode node, Function<PaneId, String> session) {
        return switch (node) {
            case LayoutNode.Leaf(var pane) -> new Node(session.apply(pane), null, null);
            case LayoutNode.Split(var axis, var children) -> new Node(null, axis, children.stream()
                    .map(child -> new Part(child.weight(), save(child.node(), session)))
                    .toList());
        };
    }

    private static LayoutNode restore(Node node, Panes panes) {
        if (node.session() != null) {
            return new LayoutNode.Leaf(panes.newPane(checkText(node.session())));
        }
        if (node.axis() == null) {
            throw new IllegalArgumentException("A split needs an axis");
        }
        return new LayoutNode.Split(node.axis(), node.children().stream()
                .map(part -> new LayoutNode.Child(restore(part.node(), panes), part.weight()))
                .toList());
    }

    /** Counts the panes. Splits alternate axis, so valid data cannot be deeper than its panes. */
    private static int count(Node node, int depth) {
        if (depth > MAX_PANES) {
            throw new IllegalArgumentException("Too many levels");
        }
        return node.session() != null
                ? 1
                : node.children().stream().mapToInt(part -> count(part.node(), depth + 1)).sum();
    }

    private static String checkText(String text) {
        if (text.length() > MAX_TEXT) {
            throw new IllegalArgumentException("Text too long");
        }
        return text;
    }
}
