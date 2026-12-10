package app.tessilla.layout;

import java.util.HashSet;
import java.util.List;
import java.util.stream.Stream;

/** An immutable tree of panes. Use {@link Layouts} to transform it. */
public sealed interface LayoutNode {

    /** Panes in reading order. */
    Stream<PaneId> panes();

    default boolean contains(PaneId pane) {
        return panes().anyMatch(pane::equals);
    }

    record Leaf(PaneId pane) implements LayoutNode {

        @Override
        public Stream<PaneId> panes() {
            return Stream.of(pane);
        }
    }

    /** A child of a split and the share of space it takes. */
    record Child(LayoutNode node, double weight) {
    }

    /**
     * Two or more children placed along an axis. Weights add up to 1, no child is a split along the
     * same axis, and no pane appears twice.
     */
    record Split(Axis axis, List<Child> children) implements LayoutNode {

        private static final double TOLERANCE = 1e-6;

        public Split {
            children = List.copyOf(children);
            if (children.size() < 2) {
                throw new IllegalArgumentException("A split needs at least two children");
            }
            double total = 0;
            for (var child : children) {
                if (!(child.weight() > 0)) {
                    throw new IllegalArgumentException("Weights must be positive");
                }
                if (child.node() instanceof Split(var childAxis, _) && childAxis == axis) {
                    throw new IllegalArgumentException("Nested splits must alternate axis");
                }
                total += child.weight();
            }
            if (Math.abs(total - 1) > TOLERANCE) {
                throw new IllegalArgumentException("Weights must add up to 1");
            }
            var seen = new HashSet<PaneId>();
            if (!children.stream().flatMap(child -> child.node().panes()).allMatch(seen::add)) {
                throw new IllegalArgumentException("A pane appears more than once");
            }
        }

        @Override
        public Stream<PaneId> panes() {
            return children.stream().flatMap(child -> child.node().panes());
        }
    }
}
