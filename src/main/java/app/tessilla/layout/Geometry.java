package app.tessilla.layout;

import app.tessilla.layout.LayoutNode.Leaf;
import app.tessilla.layout.LayoutNode.Split;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Position of every pane and divider of a layout. */
public record Geometry(Map<PaneId, Rect> panes, List<Divider> dividers) {

    /**
     * The gap after child {@code index} of the split at {@code path}.
     *
     * @param extent space shared by the children of the split, used to turn pixels into weights
     */
    public record Divider(List<Integer> path, int index, Axis axis, Rect area, double extent) {
    }

    public static Geometry compute(LayoutNode root, Rect bounds, double gap) {
        var panes = new HashMap<PaneId, Rect>();
        var dividers = new ArrayList<Divider>();
        place(root, bounds, gap, List.of(), panes, dividers);
        return new Geometry(Map.copyOf(panes), List.copyOf(dividers));
    }

    private static void place(LayoutNode node, Rect bounds, double gap, List<Integer> path,
                              Map<PaneId, Rect> panes, List<Divider> dividers) {
        switch (node) {
            case Leaf(var pane) -> panes.put(pane, bounds);
            case Split(var axis, var children) -> {
                double extent = Math.max(0, bounds.length(axis) - gap * (children.size() - 1));
                double position = bounds.start(axis);
                for (int i = 0; i < children.size(); i++) {
                    var child = children.get(i);
                    double length = extent * child.weight();
                    var childPath = new ArrayList<>(path);
                    childPath.add(i);
                    place(child.node(), bounds.slice(axis, position, length), gap,
                            List.copyOf(childPath), panes, dividers);
                    position += length;
                    if (i < children.size() - 1) {
                        dividers.add(new Divider(path, i, axis, bounds.slice(axis, position, gap), extent));
                        position += gap;
                    }
                }
            }
        }
    }
}
