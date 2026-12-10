package app.tessilla.layout;

import app.tessilla.layout.LayoutNode.Child;
import app.tessilla.layout.LayoutNode.Leaf;
import app.tessilla.layout.LayoutNode.Split;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;

/** Pure operations on layout trees. */
public final class Layouts {

    /** Smallest share a divider can leave to a child, unless the child is already smaller. */
    static final double MIN_WEIGHT = 0.05;

    private Layouts() {
    }

    /** Places {@code added} beside {@code target}, giving it half of the target's space. */
    public static LayoutNode insert(LayoutNode root, PaneId target, Side side, LayoutNode added) {
        requirePane(root, target);
        return replace(root, target, leaf -> {
            var existing = new Child(leaf, 0.5);
            var incoming = new Child(added, 0.5);
            return split(side.axis(), side.leading() ? List.of(incoming, existing) : List.of(existing, incoming));
        });
    }

    /** Removes a pane; its siblings take over its space. Empty when it was the only pane. */
    public static Optional<LayoutNode> remove(LayoutNode root, PaneId pane) {
        requirePane(root, pane);
        return without(root, pane);
    }

    /** Exchanges two panes of the same tree. */
    public static LayoutNode swap(LayoutNode root, PaneId first, PaneId second) {
        requirePane(root, first);
        requirePane(root, second);
        return mapPanes(root, pane -> pane.equals(first) ? second : pane.equals(second) ? first : pane);
    }

    /** Puts {@code replacement}, which must not be in the tree yet, in the place of {@code pane}. */
    public static LayoutNode substitute(LayoutNode root, PaneId pane, PaneId replacement) {
        requirePane(root, pane);
        return mapPanes(root, current -> current.equals(pane) ? replacement : current);
    }

    /**
     * Moves the divider after child {@code index} of the split found by following {@code path}.
     *
     * @param delta share of the split to move, positive towards its end
     */
    public static LayoutNode resize(LayoutNode root, List<Integer> path, int index, double delta) {
        if (!(root instanceof Split(var axis, var children))) {
            throw new IllegalArgumentException("The path does not lead to a split");
        }
        var changed = new ArrayList<>(children);
        if (!path.isEmpty()) {
            int step = path.getFirst();
            var child = children.get(step);
            changed.set(step, new Child(
                    resize(child.node(), path.subList(1, path.size()), index, delta), child.weight()));
            return new Split(axis, changed);
        }
        var before = children.get(index);
        var after = children.get(index + 1);
        double lowest = Math.min(0, MIN_WEIGHT - before.weight());
        double highest = Math.max(0, after.weight() - MIN_WEIGHT);
        double applied = Math.clamp(delta, lowest, highest);
        changed.set(index, new Child(before.node(), before.weight() + applied));
        changed.set(index + 1, new Child(after.node(), after.weight() - applied));
        return new Split(axis, changed);
    }

    /** Finds the pane that touches the given side of {@code pane} along the longest edge. */
    public static Optional<PaneId> neighbor(LayoutNode root, PaneId pane, Side side) {
        requirePane(root, pane);
        var areas = Geometry.compute(root, new Rect(0, 0, 1, 1), 0).panes();
        var from = areas.get(pane);
        var along = side.axis();
        var across = along == Axis.HORIZONTAL ? Axis.VERTICAL : Axis.HORIZONTAL;
        double edge = side.leading() ? from.start(along) : from.start(along) + from.length(along);

        PaneId best = null;
        double bestOverlap = 1e-9;
        for (var candidate : root.panes().toList()) {
            var area = areas.get(candidate);
            double facing = side.leading() ? area.start(along) + area.length(along) : area.start(along);
            if (candidate.equals(pane) || Math.abs(facing - edge) > 1e-9) {
                continue;
            }
            double overlap = Math.min(from.start(across) + from.length(across),
                    area.start(across) + area.length(across))
                    - Math.max(from.start(across), area.start(across));
            if (overlap > bestOverlap + 1e-9) {
                best = candidate;
                bestOverlap = overlap;
            }
        }
        return Optional.ofNullable(best);
    }

    private static Optional<LayoutNode> without(LayoutNode node, PaneId pane) {
        return switch (node) {
            case Leaf(var current) -> current.equals(pane) ? Optional.empty() : Optional.of(node);
            case Split(var axis, var children) -> {
                var kept = new ArrayList<Child>();
                for (var child : children) {
                    without(child.node(), pane).ifPresent(left -> kept.add(new Child(left, child.weight())));
                }
                yield Optional.of(kept.size() == 1 ? kept.getFirst().node() : split(axis, kept));
            }
        };
    }

    private static LayoutNode replace(LayoutNode node, PaneId target, UnaryOperator<LayoutNode> change) {
        return switch (node) {
            case Leaf(var pane) -> pane.equals(target) ? change.apply(node) : node;
            case Split(var axis, var children) -> split(axis, children.stream()
                    .map(child -> new Child(replace(child.node(), target, change), child.weight()))
                    .toList());
        };
    }

    private static LayoutNode mapPanes(LayoutNode node, UnaryOperator<PaneId> change) {
        return switch (node) {
            case Leaf(var pane) -> new Leaf(change.apply(pane));
            case Split(var axis, var children) -> new Split(axis, children.stream()
                    .map(child -> new Child(mapPanes(child.node(), change), child.weight()))
                    .toList());
        };
    }

    /** Builds a split, absorbing children along the same axis and scaling weights to add up to 1. */
    private static Split split(Axis axis, List<Child> children) {
        var flat = new ArrayList<Child>();
        for (var child : children) {
            if (child.node() instanceof Split(var childAxis, var nested) && childAxis == axis) {
                nested.forEach(inner -> flat.add(new Child(inner.node(), inner.weight() * child.weight())));
            } else {
                flat.add(child);
            }
        }
        double total = flat.stream().mapToDouble(Child::weight).sum();
        return new Split(axis, flat.stream()
                .map(child -> new Child(child.node(), child.weight() / total))
                .toList());
    }

    private static void requirePane(LayoutNode root, PaneId pane) {
        if (!root.contains(pane)) {
            throw new IllegalArgumentException("Unknown pane: " + pane);
        }
    }
}
