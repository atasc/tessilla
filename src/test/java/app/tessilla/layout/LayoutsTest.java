package app.tessilla.layout;

import app.tessilla.layout.LayoutNode.Child;
import app.tessilla.layout.LayoutNode.Leaf;
import app.tessilla.layout.LayoutNode.Split;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LayoutsTest {

    private static final PaneId A = new PaneId(1);
    private static final PaneId B = new PaneId(2);
    private static final PaneId C = new PaneId(3);
    private static final PaneId D = new PaneId(4);

    @Test
    void insertHalvesTheTargetAndKeepsSplitsFlat() {
        var root = Layouts.insert(new Leaf(A), A, Side.RIGHT, new Leaf(B));
        root = Layouts.insert(root, B, Side.LEFT, new Leaf(C));
        assertEquals(new Split(Axis.HORIZONTAL, List.of(
                new Child(new Leaf(A), 0.5), new Child(new Leaf(C), 0.25), new Child(new Leaf(B), 0.25))), root);
    }

    @Test
    void insertAcceptsWholeTrees() {
        var added = Layouts.insert(new Leaf(C), C, Side.BOTTOM, new Leaf(D));
        var root = Layouts.insert(new Leaf(A), A, Side.TOP, added);
        assertEquals(List.of(C, D, A), root.panes().toList());
        assertEquals(3, ((Split) root).children().size());
    }

    @Test
    void removeCollapsesSplitsAndGivesSpaceBack() {
        var root = Layouts.insert(new Leaf(A), A, Side.RIGHT, new Leaf(B));
        root = Layouts.insert(root, B, Side.BOTTOM, new Leaf(C));
        root = Layouts.insert(root, C, Side.RIGHT, new Leaf(D));

        var collapsed = (Split) Layouts.remove(root, B).orElseThrow();
        assertEquals(Axis.HORIZONTAL, collapsed.axis());
        assertEquals(List.of(0.5, 0.25, 0.25), collapsed.children().stream().map(Child::weight).toList());
        assertEquals(Optional.empty(), Layouts.remove(new Leaf(A), A));
    }

    @Test
    void swapKeepsShape() {
        var root = Layouts.insert(new Leaf(A), A, Side.RIGHT, new Leaf(B));
        assertEquals(List.of(B, A), Layouts.swap(root, A, B).panes().toList());
    }

    @Test
    void resizeRespectsMinimumAndOnlyTouchesAdjacentChildren() {
        var root = Layouts.insert(new Leaf(A), A, Side.RIGHT, new Leaf(B));
        root = Layouts.insert(root, B, Side.RIGHT, new Leaf(C));
        var grown = (Split) Layouts.resize(root, List.of(), 0, 10);
        assertEquals(0.70, grown.children().get(0).weight(), 1e-9);
        assertEquals(Layouts.MIN_WEIGHT, grown.children().get(1).weight(), 1e-9);
        assertEquals(0.25, grown.children().get(2).weight(), 1e-9);
    }

    @Test
    void resizeNeverShrinksAnAlreadySmallChildFurther() {
        LayoutNode root = new Split(Axis.HORIZONTAL, List.of(
                new Child(new Leaf(A), 0.02), new Child(new Leaf(B), 0.98)));
        assertEquals(root, Layouts.resize(root, List.of(), 0, -0.01));
        assertEquals(0.12, ((Split) Layouts.resize(root, List.of(), 0, 0.1)).children().getFirst().weight(), 1e-9);
    }

    @Test
    void resizeFollowsThePath() {
        var root = Layouts.insert(new Leaf(A), A, Side.RIGHT, new Leaf(B));
        root = Layouts.insert(root, B, Side.BOTTOM, new Leaf(C));
        var resized = Layouts.resize(root, List.of(1), 0, 0.2);
        var areas = Geometry.compute(resized, new Rect(0, 0, 100, 100), 0).panes();
        assertEquals(70, areas.get(B).height(), 1e-9);
        assertEquals(50, areas.get(A).width(), 1e-9);
    }

    @Test
    void neighborPrefersTheLongestSharedEdge() {
        var root = Layouts.insert(new Leaf(A), A, Side.RIGHT, new Leaf(B));
        root = Layouts.insert(root, B, Side.BOTTOM, new Leaf(C));
        root = Layouts.resize(root, List.of(1), 0, -0.2);
        assertEquals(Optional.of(C), Layouts.neighbor(root, A, Side.RIGHT));
        assertEquals(Optional.of(A), Layouts.neighbor(root, B, Side.LEFT));
        assertEquals(Optional.of(C), Layouts.neighbor(root, B, Side.BOTTOM));
        assertEquals(Optional.empty(), Layouts.neighbor(root, A, Side.TOP));
    }

    @Test
    void geometryFillsTheAreaAndDescribesDividers() {
        var root = Layouts.insert(new Leaf(A), A, Side.RIGHT, new Leaf(B));
        root = Layouts.insert(root, B, Side.BOTTOM, new Leaf(C));
        var geometry = Geometry.compute(root, new Rect(10, 20, 206, 106), 6);
        assertEquals(new Rect(10, 20, 100, 106), geometry.panes().get(A));
        assertEquals(new Rect(116, 20, 100, 50), geometry.panes().get(B));
        assertEquals(new Rect(116, 76, 100, 50), geometry.panes().get(C));
        assertEquals(List.of(List.of(1), List.of()),
                geometry.dividers().stream().map(Geometry.Divider::path).sorted((a, b) -> b.size() - a.size()).toList());
        assertTrue(geometry.dividers().stream().allMatch(divider -> divider.extent() > 0));
    }

    @Test
    void invalidTreesAreRejected() {
        var half = new Child(new Leaf(A), 0.5);
        assertThrows(IllegalArgumentException.class, () -> new Split(Axis.VERTICAL, List.of(half)));
        assertThrows(IllegalArgumentException.class, () -> new Split(Axis.VERTICAL, List.of(half, half)));
        assertThrows(IllegalArgumentException.class, () -> Layouts.remove(new Leaf(A), B));
        assertThrows(IllegalArgumentException.class, () -> Layouts.insert(new Leaf(A), A, Side.LEFT, new Leaf(A)));
        assertThrows(IllegalArgumentException.class,
                () -> Layouts.resize(new Leaf(A), List.of(), 0, 0.1));
    }
}
