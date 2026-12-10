package app.tessilla.ui;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.event.EventHandler;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.input.DragEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.robot.Robot;
import javafx.stage.Window;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lets the pointer go after a drag that ends in a window of Tessilla, before what the drop does.
 *
 * <p>On Linux, JavaFX grabs the pointer when the mouse moves with a button down. The end of the
 * button is taken by the drag of GTK, so JavaFX keeps thinking the button is down, and grabs the
 * pointer again at the next change of cursor. The whole desktop then sends its clicks to the
 * window where the drag began. When a modal dialog opens at that moment, for example the
 * question about files that already exist, that window ignores the clicks and nothing on the
 * desktop can be clicked any more. Only a click that JavaFX sees end lets the pointer go: this
 * class makes one where the drag ended, hidden from the windows, and only then does the drop.
 */
final class DragRelease {

    /** Longest wait for the click: what the drop does must happen anyway. */
    private static final Duration LONGEST = Duration.millis(800);
    private static final boolean NEEDED = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT).contains("linux");

    private static final List<Runnable> waiting = new ArrayList<>();
    private static final List<Scene> hiding = new ArrayList<>();
    private static final EventHandler<MouseEvent> HIDE = DragRelease::hide;
    private static PauseTransition timeout;

    private DragRelease() {
    }

    /** For a node that starts drags: when one ends in Tessilla, lets the pointer go. */
    static void install(Node source) {
        source.addEventHandler(DragEvent.DRAG_DONE, event -> {
            if (event.getGestureTarget() != null) {
                release();
            } else {
                finish();
            }
        });
    }

    /** Does what a drop asks once the pointer is free, and never during the drag. */
    static void afterDrop(DragEvent drop, Runnable action) {
        if (!NEEDED || drop.getGestureSource() == null) {
            // From another application, which grabbed the pointer itself.
            Platform.runLater(action);
            return;
        }
        waiting.add(action);
        startTimeout();
    }

    private static void release() {
        if (!NEEDED || !hiding.isEmpty()) {
            finish();
            return;
        }
        var robot = new Robot();
        var pointer = robot.getMousePosition();
        var windows = Window.getWindows().stream()
                .filter(Window::isShowing)
                .filter(window -> window.getScene() != null)
                .toList();
        boolean inTessilla = windows.stream().anyMatch(window ->
                pointer.getX() >= window.getX() && pointer.getX() < window.getX() + window.getWidth()
                        && pointer.getY() >= window.getY() && pointer.getY() < window.getY() + window.getHeight());
        if (!inTessilla) {
            // The click would go to another application.
            finish();
            return;
        }
        for (var window : windows) {
            window.getScene().addEventFilter(MouseEvent.ANY, HIDE);
            hiding.add(window.getScene());
        }
        startTimeout();
        robot.mousePress(MouseButton.PRIMARY);
        robot.mouseRelease(MouseButton.PRIMARY);
    }

    private static void hide(MouseEvent event) {
        event.consume();
        if (event.getEventType() == MouseEvent.MOUSE_RELEASED) {
            // The click that follows the release comes before this.
            Platform.runLater(DragRelease::finish);
        }
    }

    private static void startTimeout() {
        if (timeout == null) {
            timeout = new PauseTransition(LONGEST);
            timeout.setOnFinished(_ -> finish());
        }
        timeout.playFromStart();
    }

    private static void finish() {
        if (timeout != null) {
            timeout.stop();
        }
        hiding.forEach(scene -> scene.removeEventFilter(MouseEvent.ANY, HIDE));
        hiding.clear();
        var actions = List.copyOf(waiting);
        waiting.clear();
        actions.forEach(Runnable::run);
    }
}
