package app.tessilla.testing;

import javafx.event.Event;
import javafx.event.EventTarget;
import javafx.scene.input.InputEvent;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;

/**
 * Keeps the real mouse and keyboard out of a test window, so using the computer during the tests
 * does not change their result. Only events sent with {@link #send} get through. Use on the
 * JavaFX thread only.
 */
public final class IsolatedInput {

    private boolean sending;
    private int blocked;
    private int blockedMoves;

    public IsolatedInput(Stage stage) {
        stage.addEventFilter(InputEvent.ANY, event -> {
            if (!sending) {
                blocked++;
                if (event.getEventType() == MouseEvent.MOUSE_MOVED) {
                    blockedMoves++;
                }
                event.consume();
            }
        });
    }

    public void send(EventTarget target, Event event) {
        sending = true;
        try {
            Event.fireEvent(target, event);
        } finally {
            sending = false;
        }
    }

    public String summary() {
        return "real input blocked: " + blocked + " (mouse moves: " + blockedMoves + ")";
    }
}
