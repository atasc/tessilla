package app.tessilla.ui;

import app.tessilla.layout.PaneId;
import app.tessilla.layout.Rect;
import app.tessilla.layout.Side;
import app.tessilla.workspace.TabId;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.scene.Node;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.robot.Robot;
import javafx.util.Duration;

import java.util.Optional;

/**
 * Drags panes and tabs inside the window, and out of it: to another window of Tessilla, or to a
 * new one where the button is released outside them all. It uses plain mouse events, which keep
 * reaching the node where the drag began also outside the window. Until the drop it changes only
 * hints and the previewed tab, so cancelling has nothing to undo.
 */
final class DragGesture {

  static final Duration TAB_PREVIEW_DELAY = Duration.millis(500);
  private static final Duration FOLLOW_PERIOD = Duration.millis(16);
  private static final double START_DISTANCE = 8;
  /**
   * Share of a pane, on each side of its center, where a drop swaps the panes.
   */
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

  /**
   * What the gesture needs to know, and what it can do.
   */
  interface Host {

    Optional<TabId> shownTab();

    TabId tabOf(PaneId pane);

    /**
     * Shows a tab temporarily, or the selected one when {@code tab} is null.
     */
    void preview(TabId tab);

    void drop(Source source, Target target);

    /**
     * Whether a point of the screen is on this window.
     */
    boolean isOnWindow(double screenX, double screenY);

    /**
     * Shows where the source would go if released at this point outside the window, or removes
     * the hint when {@code source} is null.
     */
    void hintOutside(Source source, double screenX, double screenY);

    /**
     * Moves the source to the window at this point of the screen, or to a new window there.
     */
    void dropOutside(Source source, double screenX, double screenY);
  }

  /**
   * INCOMING shows the hints for a drag that began in another window.
   */
  private enum Phase {IDLE, ARMED, DRAGGING, CANCELLED, INCOMING}

  private final LayoutArea area;
  private final TabBar tabBar;
  private final Host host;
  private final PauseTransition hover = new PauseTransition(TAB_PREVIEW_DELAY);
  /**
   * Follows the pointer out of the window when no event says where it is: see {@link #pointerLeftWindow}.
   */
  private final Timeline follow = new Timeline(new KeyFrame(FOLLOW_PERIOD, _ -> followPointer()));
  private Robot robot;

  private Phase phase = Phase.IDLE;
  private Source source;
  private Target target;
  private TabId hovered;
  private double startX;
  private double startY;
  private double lastX;
  private double lastY;
  private boolean outside;

  DragGesture(LayoutArea area, TabBar tabBar, Host host) {
    this.area = area;
    this.tabBar = tabBar;
    this.host = host;
    follow.setCycleCount(Animation.INDEFINITE);
    hover.setOnFinished(_ -> {
      if ((phase == Phase.DRAGGING || phase == Phase.INCOMING) && hovered != null) {
        host.preview(hovered);
        update(lastX, lastY);
      }
    });
  }

  /**
   * Makes a node start a drag of {@code dragged}.
   */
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
        if (isInside(event)) {
          // The events say where the pointer is again.
          follow.stop();
          enterWindow();
          update(event.getSceneX(), event.getSceneY());
        } else {
          leaveWindow();
          host.hintOutside(source, event.getScreenX(), event.getScreenY());
        }
        event.consume();
      }
    });
    handle.addEventHandler(MouseEvent.MOUSE_RELEASED, event -> {
      if (event.getButton() != MouseButton.PRIMARY) {
        return;
      }
      if (phase == Phase.DRAGGING && !isInside(event)) {
        var droppedSource = source;
        reset();
        host.dropOutside(droppedSource, event.getScreenX(), event.getScreenY());
      } else if (phase == Phase.DRAGGING) {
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

  /**
   * The pointer left the window. Usually the events of the drag go on outside it; with the tabs in
   * place of the title bar they stop until the button is released, so its place is read from the
   * desktop until they come back.
   */
  void pointerLeftWindow() {
    if (phase == Phase.DRAGGING && follow.getStatus() != Animation.Status.RUNNING) {
      follow.play();
    }
  }

  private void followPointer() {
    if (phase != Phase.DRAGGING) {
      follow.stop();
      return;
    }
    if (robot == null) {
      robot = new Robot();
    }
    var pointer = robot.getMousePosition();
    if (!host.isOnWindow(pointer.getX(), pointer.getY())) {
      leaveWindow();
      host.hintOutside(source, pointer.getX(), pointer.getY());
    }
  }

  /**
   * On the scene, or on the frame of its window.
   */
  private boolean isInside(MouseEvent event) {
    var scene = ((Node) event.getSource()).getScene();
    return scene != null && event.getSceneX() >= 0 && event.getSceneY() >= 0
        && event.getSceneX() < scene.getWidth() && event.getSceneY() < scene.getHeight()
        || host.isOnWindow(event.getScreenX(), event.getScreenY());
  }

  /**
   * Shows where a pane or a tab dragged from another window would go, as if it were dragged here.
   * Ends with {@link #reset}.
   *
   * @return where it would go, or null for nowhere in particular
   */
  Target showIncoming(Source dragged, double sceneX, double sceneY) {
    if (phase != Phase.INCOMING) {
      reset();
      phase = Phase.INCOMING;
    }
    source = dragged;
    update(sceneX, sceneY);
    return target;
  }

  /**
   * True from the start of a drag until the button is released, even after a cancellation.
   */
  boolean isInProgress() {
    return phase == Phase.DRAGGING || phase == Phase.CANCELLED;
  }

  /**
   * Cancels the drag but keeps ignoring it until the button is released.
   */
  void cancel() {
    if (phase == Phase.DRAGGING) {
      clear();
      phase = Phase.CANCELLED;
    }
  }

  /**
   * Ends the gesture without a drop. Also used when the release event got lost.
   */
  void reset() {
    boolean dragged = phase == Phase.DRAGGING || phase == Phase.INCOMING;
    phase = Phase.IDLE;
    source = null;
    if (dragged) {
      clear();
    }
  }

  private void clear() {
    follow.stop();
    hover.stop();
    hovered = null;
    target = null;
    area.setPreview(null);
    tabBar.clearDropHints();
    host.preview(null);
    if (outside) {
      outside = false;
      host.hintOutside(null, 0, 0);
    }
  }

  /**
   * Outside, nothing in this window is a target, and the tab shown is the selected one again.
   */
  private void leaveWindow() {
    if (!outside) {
      outside = true;
      hover.stop();
      hovered = null;
      target = null;
      area.setPreview(null);
      tabBar.clearDropHints();
      host.preview(null);
    }
  }

  private void enterWindow() {
    if (outside) {
      outside = false;
      host.hintOutside(null, 0, 0);
    }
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
      return phase != Phase.INCOMING && tab.equals(host.tabOf(pane)) ? null : new IntoTab(tab);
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
      case TabSource(var dragged) when phase != Phase.INCOMING && dragged.equals(host.tabOf(pane)) -> null;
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
      case null, default -> {
      }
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
