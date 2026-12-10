package app.tessilla.workspace;

import app.tessilla.layout.LayoutNode;
import app.tessilla.layout.LayoutNode.Leaf;
import app.tessilla.layout.Layouts;
import app.tessilla.layout.PaneId;
import app.tessilla.layout.Side;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The tabs of a window. Immutable: each operation returns a complete new state, so moving panes
 * between tabs either happens entirely or not at all. Operations that would change nothing return
 * the same instance.
 *
 * @param selected the visible tab, empty only when there are no tabs
 */
public record Workspace(List<TabState> tabs, Optional<TabId> selected) {

    public static final Workspace EMPTY = new Workspace(List.of(), Optional.empty());

    public Workspace {
        tabs = List.copyOf(tabs);
        var tabIds = new HashSet<TabId>();
        var paneIds = new HashSet<PaneId>();
        for (var tab : tabs) {
            if (!tabIds.add(tab.id()) || !tab.root().panes().allMatch(paneIds::add)) {
                throw new IllegalArgumentException("Duplicate tab or pane");
            }
        }
        if (tabs.isEmpty() ? selected.isPresent() : selected.filter(tabIds::contains).isEmpty()) {
            throw new IllegalArgumentException("The selected tab is missing");
        }
    }

    public Optional<TabState> selectedTab() {
        return selected.map(this::tab);
    }

    public TabState tab(TabId id) {
        return tabs.get(indexOf(id));
    }

    public TabState tabOf(PaneId pane) {
        return tabs.stream().filter(tab -> tab.root().contains(pane)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown pane: " + pane));
    }

    public Stream<PaneId> panes() {
        return tabs.stream().flatMap(tab -> tab.root().panes());
    }

    /** Adds a tab after the selected one and selects it. */
    public Workspace addTab(TabId id, PaneId pane) {
        return addTab(new TabState(id, "", new Leaf(pane), pane, false));
    }

    /** Adds a complete tab after the selected one and selects it. */
    public Workspace addTab(TabState tab) {
        return insertTab(tab, selected.map(current -> indexOf(current) + 1).orElse(0));
    }

    public Workspace select(TabId id) {
        indexOf(id);
        return selected.equals(Optional.of(id)) ? this : new Workspace(tabs, Optional.of(id));
    }

    /** Selects the tab {@code offset} positions away, wrapping around. */
    public Workspace selectRelative(int offset) {
        return selected.map(id -> select(tabs.get(Math.floorMod(indexOf(id) + offset, tabs.size())).id()))
                .orElse(this);
    }

    public Workspace rename(TabId id, String name) {
        return update(tab(id).withName(name));
    }

    public Workspace closeTab(TabId id) {
        int index = indexOf(id);
        var remaining = new ArrayList<>(tabs);
        remaining.remove(index);
        if (remaining.isEmpty()) {
            return EMPTY;
        }
        var next = selected.equals(Optional.of(id))
                ? Optional.of(remaining.get(Math.min(index, remaining.size() - 1)).id())
                : selected;
        return new Workspace(remaining, next);
    }

    /** Moves a tab into a gap between tabs: gap {@code n} is the one before the current tab {@code n}. */
    public Workspace moveTabToGap(TabId id, int gap) {
        int from = indexOf(id);
        int to = gap > from ? gap - 1 : gap;
        if (to == from) {
            return this;
        }
        var reordered = new ArrayList<>(tabs);
        reordered.add(to, reordered.remove(from));
        return new Workspace(reordered, selected);
    }

    /** Selects the pane's tab and gives the pane its focus. */
    public Workspace focus(PaneId pane) {
        var tab = tabOf(pane);
        return update(tab.withFocus(pane)).select(tab.id());
    }

    public Workspace focusNeighbor(Side side) {
        return neighbor(side).map(this::focus).orElse(this);
    }

    /** Exchanges the focused pane with its neighbor and keeps it focused. */
    public Workspace swapWithNeighbor(Side side) {
        return neighbor(side)
                .map(other -> swapPanes(selectedTab().orElseThrow().focused(), other))
                .orElse(this);
    }

    public Workspace toggleMaximized(PaneId pane) {
        var focused = focus(pane);
        var tab = focused.tabOf(pane);
        boolean wasMaximized = tabOf(pane).maximized() && tab.maximized();
        return focused.update(tab.withMaximized(!wasMaximized));
    }

    /** Adds a new pane beside {@code target} and focuses it. */
    public Workspace splitPane(PaneId target, Side side, PaneId added) {
        var tab = tabOf(target);
        return update(tab.withLayout(Layouts.insert(tab.root(), target, side, new Leaf(added)), added))
                .select(tab.id());
    }

    /** Removes a pane, and its tab when it was the last pane in it. */
    public Workspace closePane(PaneId pane) {
        var tab = tabOf(pane);
        return Layouts.remove(tab.root(), pane)
                .map(rest -> update(tab.withLayout(rest, focusAfterRemoving(tab, pane, rest))))
                .orElseGet(() -> closeTab(tab.id()));
    }

    /** Moves a pane beside another one, in the same tab or in a different one, and focuses it. */
    public Workspace movePane(PaneId pane, PaneId target, Side side) {
        tabOf(pane);
        var destination = tabOf(target).id();
        if (pane.equals(target)) {
            return this;
        }
        var detached = closePane(pane);
        var tab = detached.tab(destination);
        var root = Layouts.insert(tab.root(), target, side, new Leaf(pane));
        return detached.update(tab.withLayout(root, pane)).select(destination);
    }

    /** Exchanges two panes, in the same tab or in different ones, and focuses the first. */
    public Workspace swapPanes(PaneId pane, PaneId target) {
        var from = tabOf(pane);
        var to = tabOf(target);
        if (pane.equals(target)) {
            return this;
        }
        if (from.id().equals(to.id())) {
            return update(from.withLayout(Layouts.swap(from.root(), pane, target), pane)).select(to.id());
        }
        var changedFrom = from.withLayout(Layouts.substitute(from.root(), pane, target),
                from.focused().equals(pane) ? target : from.focused());
        var changedTo = to.withLayout(Layouts.substitute(to.root(), target, pane), pane);
        // Both tabs must change in one step: in between, a pane would be in two tabs or in none.
        return new Workspace(tabs.stream()
                .map(tab -> tab.id().equals(from.id()) ? changedFrom : tab.id().equals(to.id()) ? changedTo : tab)
                .toList(), Optional.of(to.id()));
    }

    /** Moves a pane to a new tab in the given gap. A pane that is alone takes its whole tab along. */
    public Workspace movePaneToNewTab(PaneId pane, TabId newTab, int gap) {
        var tab = tabOf(pane);
        if (tab.root() instanceof Leaf) {
            return moveTabToGap(tab.id(), gap).select(tab.id());
        }
        return closePane(pane).insertTab(new TabState(newTab, "", new Leaf(pane), pane, false), gap);
    }

    /** Moves all the panes of a tab beside {@code target}, keeping their arrangement. */
    public Workspace mergeTab(TabId source, PaneId target, Side side) {
        var moved = tab(source);
        var destination = tabOf(target);
        if (destination.id().equals(source)) {
            return this;
        }
        var root = Layouts.insert(destination.root(), target, side, moved.root());
        return closeTab(source)
                .update(destination.withLayout(root, moved.focused()))
                .select(destination.id());
    }

    /** Moves a divider. See {@link Layouts#resize}. */
    public Workspace resize(TabId id, List<Integer> path, int index, double delta) {
        var tab = tab(id);
        return update(tab.withRoot(Layouts.resize(tab.root(), path, index, delta)));
    }

    private Optional<PaneId> neighbor(Side side) {
        return selectedTab().flatMap(tab -> Layouts.neighbor(tab.root(), tab.focused(), side));
    }

    private static PaneId focusAfterRemoving(TabState tab, PaneId removed, LayoutNode rest) {
        if (!tab.focused().equals(removed)) {
            return tab.focused();
        }
        return Stream.of(Side.LEFT, Side.TOP, Side.RIGHT, Side.BOTTOM)
                .flatMap(side -> Layouts.neighbor(tab.root(), removed, side).stream())
                .findFirst()
                .orElseGet(() -> rest.panes().findFirst().orElseThrow());
    }

    private Workspace insertTab(TabState tab, int index) {
        var changed = new ArrayList<>(tabs);
        changed.add(index, tab);
        return new Workspace(changed, Optional.of(tab.id()));
    }

    private Workspace update(TabState changed) {
        int index = indexOf(changed.id());
        if (tabs.get(index).equals(changed)) {
            return this;
        }
        var updated = new ArrayList<>(tabs);
        updated.set(index, changed);
        return new Workspace(updated, selected);
    }

    private int indexOf(TabId id) {
        for (int i = 0; i < tabs.size(); i++) {
            if (tabs.get(i).id().equals(id)) {
                return i;
            }
        }
        throw new IllegalArgumentException("Unknown tab: " + id);
    }
}
