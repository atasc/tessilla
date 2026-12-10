package app.tessilla.ui;

import app.tessilla.layout.PaneId;
import app.tessilla.layout.Rect;
import app.tessilla.layout.Side;
import app.tessilla.workspace.TabId;
import javafx.animation.PauseTransition;
import javafx.scene.Node;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.util.Duration;

import java.util.Optional;

/**
 * Drags panes and tabs inside the window. It uses plain mouse events, because nothing is ever
 * dragged to another window. Until the drop it changes only hints and the previewed tab, so
 * cancelling has nothing to undo.
 */
final class DragGesture {

    static final Duration TAB_PREVIEW_DELAY = Duration.millis(500);
    private static final double START_DISTANCE = 8;
    /** Share of a pane, on each side of its center, where a drop swaps the panes. */
    private static final double SWAP_ZONE = 1.0 / 6;

    sealed interface Source {
    }

    record PaneSource(PaneId pane) implements Source {
    }

    record TabSource(TabId tab) implements Source {
    }

    sealed interface Target {
    }

    record Beside(PaneId pane, Side side) implements Target {
    }

    record Swap(PaneId pane) implements Target {
    }

    record IntoTab(TabId tab) implements Target {
    }

    record Gap(int index) implements Target {
    }

    /** What the gesture needs to know, and what it can do. */
    interface Host {

        Optional<TabId> shownTab();

        TabId tabOf(PaneId pane);

        /** Shows a tab temporarily, or the selected one when {@code tab} is null. */
        void preview(TabId tab);

        void drop(Source source, Target target);
    }

    private enum Phase { IDLE, ARMED, DRAGGING, CANCELLED }

    private final LayoutArea area;
    private final TabBar tabBar;
    private final Host host;
    private final PauseTransition hover = new PauseTransition(TAB_PREVIEW_DELAY);

    private Phase phase = Phase.IDLE;
    private Source source;
    private Target target;
    private TabId hovered;
    private double startX;
    private double startY;
    private double lastX;
    private double lastY;

    DragGesture(LayoutArea area, TabBar tabBar, Host host) {
        this.area = area;
        this.tabBar = tabBar;
        this.host = host;
        hover.setOnFinished(_ -> {
            if (phase == Phase.DRAGGING && hovered != null) {
                host.preview(hovered);
                update(lastX, lastY);
            }
        });
    }

    /** Makes a node start a drag of {@code dragged}. */
    void install(Node handle, Source dragged) {
        handle.addEventHandler(MouseEvent.MOUSE_PRESSED, event -> {
            reset();
            if (event.getButton() == MouseButton.PRIMARY) {
                phase = Phase.ARMED;
                source = dragged;
                startX = event.getSceneX();
                startY = event.getSceneY();
            }
        });
        handle.addEventHandler(MouseEvent.MOUSE_DRAGGED, event -> {
            if (phase == Phase.ARMED
                    && Math.hypot(event.getSceneX() - startX, event.getSceneY() - startY) >= START_DISTANCE) {
                phase = Phase.DRAGGING;
            }
            if (phase == Phase.DRAGGING) {
                update(event.getSceneX(), event.getSceneY());
                event.consume();
            }
        });
        handle.addEventHandler(MouseEvent.MOUSE_RELEASED, event -> {
            if (event.getButton() != MouseButton.PRIMARY) {
                return;
            }
            if (phase == Phase.DRAGGING) {
                update(event.getSceneX(), event.getSceneY());
                var droppedSource = source;
                var droppedTarget = target;
                reset();
                if (droppedTarget != null) {
                    host.drop(droppedSource, droppedTarget);
                }
            } else {
                reset();
            }
        });
    }

    /** True from the start of a drag until the button is released, even after a cancellation. */
    boolean isInProgress() {
        return phase == Phase.DRAGGING || phase == Phase.CANCELLED;
    }

    /** Cancels the drag but keeps ignoring it until the button is released. */
    void cancel() {
        if (phase == Phase.DRAGGING) {
            clear();
            phase = Phase.CANCELLED;
        }
    }

    /** Ends the gesture without a drop. Also used when the release event got lost. */
    void reset() {
        boolean dragged = phase == Phase.DRAGGING;
        phase = Phase.IDLE;
        source = null;
        if (dragged) {
            clear();
        }
    }

    private void clear() {
        hover.stop();
        hovered = null;
        target = null;
        area.setPreview(null);
        tabBar.clearDropHints();
        host.preview(null);
    }

    private void update(double sceneX, double sceneY) {
        lastX = sceneX;
        lastY = sceneY;
        var tab = tabBar.tabAt(sceneX, sceneY).orElse(null);
        updateHover(tab);

        var barPoint = tabBar.sceneToLocal(sceneX, sceneY);
        var areaPoint = area.sceneToLocal(sceneX, sceneY);
        if (tabBar.contains(barPoint)) {
            target = targetOnTabBar(tab, sceneX);
        } else if (area.contains(areaPoint)) {
            target = area.paneAt(areaPoint.getX(), areaPoint.getY())
                    .map(pane -> targetOnPane(pane, areaPoint.getX(), areaPoint.getY()))
                    .orElse(null);
        } else {
            target = null;
        }
        showHint();
    }

    private void updateHover(TabId tab) {
        if (tab == null || host.shownTab().equals(Optional.of(tab))) {
            hover.stop();
            hovered = null;
        } else if (!tab.equals(hovered)) {
            hovered = tab;
            hover.playFromStart();
        }
    }

    private Target targetOnTabBar(TabId tab, double sceneX) {
        if (source instanceof PaneSource(var pane) && tab != null && tabBar.isOverCenter(tab, sceneX)) {
            return tab.equals(host.tabOf(pane)) ? null : new IntoTab(tab);
        }
        return new Gap(tabBar.gapAt(sceneX));
    }

    private Target targetOnPane(PaneId pane, double x, double y) {
        var bounds = area.areaOf(pane);
        double across = (x - bounds.x()) / bounds.width() - 0.5;
        double down = (y - bounds.y()) / bounds.height() - 0.5;
        var side = Math.abs(across) >= Math.abs(down)
                ? (across < 0 ? Side.LEFT : Side.RIGHT)
                : (down < 0 ? Side.TOP : Side.BOTTOM);
        return switch (source) {
            case PaneSource(var dragged) when dragged.equals(pane) -> null;
            case PaneSource _ when Math.abs(across) < SWAP_ZONE && Math.abs(down) < SWAP_ZONE -> new Swap(pane);
            case TabSource(var dragged) when dragged.equals(host.tabOf(pane)) -> null;
            case PaneSource _, TabSource _ -> new Beside(pane, side);
        };
    }

    private void showHint() {
        tabBar.clearDropHints();
        area.setPreview(switch (target) {
            case Beside(var pane, var side) -> half(area.areaOf(pane), side);
            case Swap(var pane) -> area.areaOf(pane);
            case null, default -> null;
        });
        switch (target) {
            case Gap(var index) -> tabBar.showGap(index);
            case IntoTab(var tab) -> tabBar.showDropInto(tab);
            case null, default -> { }
        }
    }

    private static Rect half(Rect area, Side side) {
        double width = area.width() / 2;
        double height = area.height() / 2;
        return switch (side) {
            case LEFT -> new Rect(area.x(), area.y(), width, area.height());
            case RIGHT -> new Rect(area.x() + width, area.y(), width, area.height());
            case TOP -> new Rect(area.x(), area.y(), area.width(), height);
            case BOTTOM -> new Rect(area.x(), area.y() + height, area.width(), height);
        };
    }
}
