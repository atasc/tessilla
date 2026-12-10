package app.tessilla.workspace;

import app.tessilla.layout.Axis;
import app.tessilla.layout.Geometry;
import app.tessilla.layout.PaneId;
import app.tessilla.layout.Rect;
import app.tessilla.layout.Side;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceTest {

    private static final TabId T1 = new TabId(1);
    private static final TabId T2 = new TabId(2);
    private static final TabId T3 = new TabId(3);
    private static final PaneId A = new PaneId(1);
    private static final PaneId B = new PaneId(2);
    private static final PaneId C = new PaneId(3);
    private static final PaneId D = new PaneId(4);

    /** Tab 1 holds A|B, tab 2 holds C and is selected. */
    private final Workspace twoTabs = Workspace.EMPTY.addTab(T1, A).splitPane(A, Side.RIGHT, B).addTab(T2, C);

    @Test
    void movesPaneToAnotherTab() {
        var moved = twoTabs.movePane(B, C, Side.TOP);
        assertEquals(List.of(A), moved.tab(T1).root().panes().toList());
        assertEquals(List.of(B, C), moved.tab(T2).root().panes().toList());
        assertEquals(B, moved.selectedTab().orElseThrow().focused());
    }

    @Test
    void movingTheLastPaneRemovesItsTab() {
        var moved = twoTabs.movePane(C, A, Side.LEFT);
        assertEquals(List.of(T1), tabIds(moved));
        assertEquals(List.of(C, A, B), moved.tab(T1).root().panes().toList());
    }

    @Test
    void swapsPanesAcrossTabs() {
        var swapped = twoTabs.swapPanes(B, C);
        assertEquals(List.of(A, C), swapped.tab(T1).root().panes().toList());
        assertEquals(List.of(B), swapped.tab(T2).root().panes().toList());
        assertEquals(C, swapped.tab(T1).focused());
        assertEquals(Optional.of(T2), swapped.selected());
    }

    @Test
    void movesPaneToNewTabOrMovesItsWholeTab() {
        var detached = twoTabs.movePaneToNewTab(A, T3, 0);
        assertEquals(List.of(T3, T1, T2), tabIds(detached));
        assertEquals(Optional.of(T3), detached.selected());

        var named = twoTabs.rename(T2, "server");
        var moved = named.movePaneToNewTab(C, T3, 0);
        assertEquals(List.of(T2, T1), tabIds(moved));
        assertEquals("server", moved.tab(T2).name());
    }

    @Test
    void mergesWholeTabKeepingItsArrangement() {
        var merged = twoTabs.mergeTab(T1, C, Side.BOTTOM);
        assertEquals(List.of(T2), tabIds(merged));
        assertEquals(List.of(C, A, B), merged.tab(T2).root().panes().toList());
        var areas = Geometry.compute(merged.tab(T2).root(), new Rect(0, 0, 100, 100), 0).panes();
        assertEquals(new Rect(0, 50, 50, 50), areas.get(A));
        assertEquals(new Rect(50, 50, 50, 50), areas.get(B));
    }

    @Test
    void movesTabsBetweenGaps() {
        var three = twoTabs.addTab(T3, D);
        assertEquals(List.of(T2, T3, T1), tabIds(three.moveTabToGap(T1, 3)));
        assertEquals(List.of(T3, T1, T2), tabIds(three.moveTabToGap(T3, 0)));
        assertSame(three, three.moveTabToGap(T2, 1));
        assertSame(three, three.moveTabToGap(T2, 2));
    }

    @Test
    void operationsWithoutEffectReturnTheSameInstance() {
        assertSame(twoTabs, twoTabs.movePane(A, A, Side.LEFT));
        assertSame(twoTabs, twoTabs.swapPanes(A, A));
        assertSame(twoTabs, twoTabs.mergeTab(T1, A, Side.LEFT));
        assertSame(twoTabs, twoTabs.focus(C));
        assertSame(twoTabs, twoTabs.focusNeighbor(Side.LEFT));
        assertSame(twoTabs, twoTabs.rename(T1, " "));
        assertThrows(IllegalArgumentException.class, () -> twoTabs.movePane(A, D, Side.LEFT));
        assertThrows(IllegalArgumentException.class, () -> twoTabs.movePane(D, D, Side.LEFT));
    }

    @Test
    void closingKeepsSelectionAndFocusNearby() {
        assertEquals(A, twoTabs.closePane(B).tab(T1).focused());
        assertEquals(Optional.of(T1), twoTabs.closeTab(T2).selected());
        assertEquals(Optional.of(T2), twoTabs.closeTab(T1).selected());
        assertSame(Workspace.EMPTY, twoTabs.closeTab(T1).closePane(C));
    }

    @Test
    void maximizingIsTemporary() {
        var maximized = twoTabs.toggleMaximized(A);
        assertTrue(maximized.tab(T1).maximized());
        assertEquals(List.of(A), maximized.tab(T1).visibleRoot().panes().toList());
        assertFalse(maximized.toggleMaximized(A).tab(T1).maximized());
        assertFalse(maximized.focusNeighbor(Side.RIGHT).tab(T1).maximized());
        assertFalse(maximized.splitPane(A, Side.BOTTOM, D).tab(T1).maximized());
        assertTrue(maximized.toggleMaximized(B).tab(T1).maximized(), "another pane becomes the maximized one");
        assertFalse(twoTabs.toggleMaximized(C).tab(T2).maximized(), "a single pane is already full size");
    }

    @Test
    void selectsRelativeTabs() {
        assertEquals(Optional.of(T1), twoTabs.selectRelative(1).selected());
        assertEquals(Optional.of(T1), twoTabs.selectRelative(-1).selected());
        assertSame(Workspace.EMPTY, Workspace.EMPTY.selectRelative(1));
    }

    /** The record constructors check the structure; this also checks that no pane is lost or added. */
    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10})
    void randomOperationsNeverLoseOrDuplicatePanes(long seed) {
        var random = new Random(seed);
        var sides = Side.values();
        long nextId = 100;
        var expected = new HashSet<PaneId>(Set.of(A));
        var workspace = Workspace.EMPTY.addTab(T1, A);

        for (int step = 0; step < 2_000; step++) {
            var panes = workspace.panes().toList();
            var pane = panes.get(random.nextInt(panes.size()));
            var target = panes.get(random.nextInt(panes.size()));
            var tab = workspace.tabs().get(random.nextInt(workspace.tabs().size()));
            var side = sides[random.nextInt(sides.length)];
            int gap = random.nextInt(workspace.tabs().size() + 1);
            int operation = random.nextInt(13);

            workspace = switch (operation) {
                case int op when op <= 1 && panes.size() < 15 -> {
                    var added = new PaneId(nextId++);
                    expected.add(added);
                    yield operation == 0
                            ? workspace.splitPane(target, side, added)
                            : workspace.addTab(new TabId(nextId++), added);
                }
                case int op when op == 2 && panes.size() > 1 -> {
                    expected.remove(pane);
                    yield workspace.closePane(pane);
                }
                case 3, 4 -> workspace.movePane(pane, target, side);
                case 5 -> workspace.swapPanes(pane, target);
                case 6 -> workspace.movePaneToNewTab(pane, new TabId(nextId++), gap);
                case 7 -> workspace.mergeTab(tab.id(), target, side);
                case 8 -> workspace.moveTabToGap(tab.id(), gap);
                case 9 -> workspace.toggleMaximized(pane);
                case 10 -> workspace.focusNeighbor(side);
                case 11 -> workspace.swapWithNeighbor(side);
                default -> {
                    var dividers = Geometry.compute(tab.root(), new Rect(0, 0, 1, 1), 0).dividers();
                    if (dividers.isEmpty()) {
                        yield workspace.focus(pane);
                    }
                    var divider = dividers.get(random.nextInt(dividers.size()));
                    yield workspace.resize(tab.id(), divider.path(), divider.index(), random.nextDouble(-1, 1));
                }
            };

            assertEquals(expected, Set.copyOf(workspace.panes().toList()), "step " + step);
            for (var current : workspace.tabs()) {
                var areas = Geometry.compute(current.root(), new Rect(0, 0, 1, 1), 0).panes().values();
                double total = areas.stream()
                        .mapToDouble(area -> area.length(Axis.HORIZONTAL) * area.length(Axis.VERTICAL)).sum();
                assertEquals(1, total, 1e-6, "step " + step);
            }
        }
    }

    private static List<TabId> tabIds(Workspace workspace) {
        return workspace.tabs().stream().map(TabState::id).toList();
    }
}
