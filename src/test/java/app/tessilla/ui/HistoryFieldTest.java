package app.tessilla.ui;

import app.tessilla.testing.Fx;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The arrows go through what was written before, as they do in the panel of Claude. */
class HistoryFieldTest {

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @Test
    void goesThroughTheTextsWrittenBeforeAndComesBack() throws Exception {
        var field = Fx.call(() -> {
            var created = new TextField();
            HistoryField.install(created, List.of("uno", "due", "tre"));
            return created;
        });

        // Up goes back in time, and stops on the oldest.
        press(field, KeyCode.UP);
        assertEquals("tre", field.getText());
        press(field, KeyCode.UP);
        press(field, KeyCode.UP);
        assertEquals("uno", field.getText());
        press(field, KeyCode.UP);
        assertEquals("uno", field.getText());
        assertEquals(3, field.getCaretPosition(), "the caret waits at the end, ready to change it");

        // Down comes back, and after the most recent there is what the user was writing.
        press(field, KeyCode.DOWN);
        assertEquals("due", field.getText());
        press(field, KeyCode.DOWN);
        press(field, KeyCode.DOWN);
        assertEquals("", field.getText());
        press(field, KeyCode.DOWN);
        assertEquals("", field.getText());
    }

    @Test
    void keepsWhatWasBeingWrittenAndEscapeBringsItBack() throws Exception {
        var field = Fx.call(() -> {
            var created = new TextField("a metà");
            HistoryField.install(created, List.of("uno", "due"));
            return created;
        });

        press(field, KeyCode.UP);
        assertEquals("due", field.getText());
        press(field, KeyCode.ESCAPE);
        assertEquals("a metà", field.getText());

        // After a change, what comes back is the new text, not the one of before.
        Fx.call(() -> {
            field.setText("altro");
            return null;
        });
        press(field, KeyCode.A);
        press(field, KeyCode.UP);
        assertEquals("due", field.getText());
        press(field, KeyCode.DOWN);
        assertEquals("altro", field.getText());
    }

    @Test
    void leavesTheFieldAloneWithoutHistory() throws Exception {
        var field = Fx.call(() -> {
            var created = new TextField("solo questo");
            HistoryField.install(created, List.of());
            return created;
        });
        press(field, KeyCode.UP);
        press(field, KeyCode.DOWN);
        assertEquals("solo questo", field.getText());
    }

    private static void press(TextField field, KeyCode code) throws Exception {
        Fx.call(() -> {
            field.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false));
            return null;
        });
    }
}
