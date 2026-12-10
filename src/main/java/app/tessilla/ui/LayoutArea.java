package app.tessilla.ui;

import app.tessilla.layout.Axis;
import app.tessilla.layout.Geometry;
import app.tessilla.layout.LayoutNode;
import app.tessilla.layout.PaneId;
import app.tessilla.layout.Rect;
import javafx.scene.Cursor;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.shape.Rectangle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Holds the frames of every tab and shows those of one layout. Frames never change parent: moving
 * a pane only changes its position and visibility, so its session is not affected.
 */
final class LayoutArea extends Pane {

    static final double GAP = 6;

    /** Receives divider movements. */
    @FunctionalInterface
    interface ResizeHandler {
        void resize(List<Integer> path, int index, double delta);
    }

    private final Map<PaneId, PaneFrame> frames = new HashMap<>();
    private final List<DividerHandle> handles = new ArrayList<>();
    private final Region preview = new Region();
    private final ResizeHandler onResize;

    private LayoutNode root;
    private Geometry geometry = new Geometry(Map.of(), List.of());
    private Rect previewArea;

    LayoutArea(ResizeHandler onResize) {
        this.onResize = onResize;
        getStyleClass().add("layout-area");
        preview.getStyleClass().add("drop-preview");
        preview.setMouseTransparent(true);
        preview.setManaged(false);
        preview.setVisible(false);
        getChildren().add(preview);

        var clip = new Rectangle();
        clip.widthProperty().bind(widthProperty());
        clip.heightProperty().bind(heightProperty());
        setClip(clip);
    }

    void add(PaneFrame frame) {
        frame.setVisible(false);
        frames.put(frame.paneId(), frame);
        getChildren().addFirst(frame);
    }

    void remove(PaneFrame frame) {
        frames.remove(frame.paneId());
        getChildren().remove(frame);
    }

    /** Shows one layout, or nothing when {@code newRoot} is null. */
    void show(LayoutNode newRoot) {
        root = newRoot;
        geometry = compute();
        frames.forEach((pane, frame) -> frame.setVisible(geometry.panes().containsKey(pane)));
        while (handles.size() < geometry.dividers().size()) {
            var handle = new DividerHandle(handles.size());
            handles.add(handle);
            getChildren().add(getChildren().indexOf(preview), handle);
        }
        for (var handle : handles) {
            handle.setVisible(handle.position < geometry.dividers().size());
        }
        requestLayout();
    }

    Optional<PaneId> paneAt(double x, double y) {
        return geometry.panes().entrySet().stream()
                .filter(entry -> entry.getValue().contains(x, y))
                .map(Map.Entry::getKey)
                .findFirst();
    }

    /** Area of a visible pane, in local coordinates. */
    Rect areaOf(PaneId pane) {
        return geometry.panes().get(pane);
    }

    /** Highlights an area, or removes the highlight when {@code area} is null. */
    void setPreview(Rect area) {
        previewArea = area;
        preview.setVisible(area != null);
        requestLayout();
    }

    @Override
    protected void layoutChildren() {
        geometry = compute();
        geometry.panes().forEach((pane, area) -> place(frames.get(pane), area));
        // A hidden terminal still runs, and its programs draw for its size: one that has never been
        // shown gets the whole area, as if it had a tab of its own, and not a size near zero.
        var whole = new Rect(0, 0, getWidth(), getHeight());
        frames.forEach((pane, frame) -> {
            if (!geometry.panes().containsKey(pane) && (frame.getWidth() < 1 || frame.getHeight() < 1)
                    && whole.width() >= 1 && whole.height() >= 1) {
                place(frame, whole);
            }
        });
        for (int i = 0; i < geometry.dividers().size(); i++) {
            var divider = geometry.dividers().get(i);
            handles.get(i).setCursor(divider.axis() == Axis.HORIZONTAL ? Cursor.H_RESIZE : Cursor.V_RESIZE);
            place(handles.get(i), divider.area());
        }
        if (previewArea != null) {
            place(preview, previewArea);
        }
    }

    private Geometry compute() {
        return root == null
                ? new Geometry(Map.of(), List.of())
                : Geometry.compute(root, new Rect(0, 0, getWidth(), getHeight()), GAP);
    }

    private void place(Region node, Rect area) {
        // Snap both edges, not the size, so that neighbors never overlap or leave a gap.
        double x = snapPositionX(area.x());
        double y = snapPositionY(area.y());
        node.resizeRelocate(x, y, snapPositionX(area.right()) - x, snapPositionY(area.bottom()) - y);
    }

    private final class DividerHandle extends Region {

        private final int position;
        private double grabOffset;

        private DividerHandle(int position) {
            this.position = position;
            getStyleClass().add("divider-handle");
            addEventHandler(MouseEvent.MOUSE_PRESSED, event -> {
                var divider = geometry.dividers().get(position);
                grabOffset = pointer(event, divider.axis()) - divider.area().start(divider.axis());
                event.consume();
            });
            addEventHandler(MouseEvent.MOUSE_DRAGGED, event -> {
                event.consume();
                if (event.getButton() != MouseButton.PRIMARY || position >= geometry.dividers().size()) {
                    return;
                }
                // Compare with the current position, so the divider stays under the pointer after a limit.
                var divider = geometry.dividers().get(position);
                double wanted = pointer(event, divider.axis()) - grabOffset;
                if (divider.extent() > 0) {
                    onResize.resize(divider.path(), divider.index(),
                            (wanted - divider.area().start(divider.axis())) / divider.extent());
                }
            });
        }

        private double pointer(MouseEvent event, Axis axis) {
            var point = LayoutArea.this.sceneToLocal(event.getSceneX(), event.getSceneY());
            return axis == Axis.HORIZONTAL ? point.getX() : point.getY();
        }
    }
}
