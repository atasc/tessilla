package app.tessilla.ui;

import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;

import java.util.List;

/**
 * Lets the arrows go through the texts written before, the most recent first, as the panel of
 * Claude does with the messages. What was being written comes back after the last one, and
 * {@code Esc} brings it back at once.
 */
final class HistoryField {

    private final TextField field;
    private final List<String> entries;
    /** Where we are among the entries; their number means "what the user was writing". */
    private int index;
    private String draft = "";
    private boolean browsing;

    /** @param entries the texts written before, the oldest first */
    static void install(TextField field, List<String> entries) {
        new HistoryField(field, entries);
    }

    private HistoryField(TextField field, List<String> entries) {
        this.field = field;
        this.entries = List.copyOf(entries);
        index = this.entries.size();
        field.addEventFilter(KeyEvent.KEY_PRESSED, this::onKey);
    }

    private void onKey(KeyEvent event) {
        if (entries.isEmpty() || event.isControlDown() || event.isAltDown() || event.isShiftDown()) {
            return;
        }
        switch (event.getCode()) {
            case UP -> {
                event.consume();
                older();
            }
            case DOWN -> {
                event.consume();
                newer();
            }
            case ESCAPE -> {
                if (browsing) {
                    // Only the first Esc comes back to the draft; the next one closes the window.
                    event.consume();
                    index = entries.size();
                    browsing = false;
                    show(draft);
                }
            }
            default -> browsing = false;
        }
    }

    private void older() {
        if (!browsing) {
            draft = field.getText();
            browsing = true;
            index = entries.size();
        }
        if (index > 0) {
            index--;
            show(entries.get(index));
        }
    }

    private void newer() {
        if (!browsing) {
            return;
        }
        index++;
        if (index >= entries.size()) {
            index = entries.size();
            browsing = false;
            show(draft);
        } else {
            show(entries.get(index));
        }
    }

    private void show(String text) {
        field.setText(text);
        field.positionCaret(text.length());
    }
}
