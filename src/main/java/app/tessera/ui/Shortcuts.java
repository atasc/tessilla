package app.tessera.ui;

import javafx.scene.Node;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Handles application shortcuts before the terminal sees any part of them. */
final class Shortcuts {

    private final Map<KeyCombination, Runnable> actions = new LinkedHashMap<>();
    private KeyCode handled;

    void add(KeyCode key, Runnable action, KeyCombination.Modifier... modifiers) {
        actions.put(new KeyCodeCombination(key, modifiers), action);
    }

    void install(Node node, BooleanSupplier enabled) {
        node.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            handled = null;
            if (!enabled.getAsBoolean()) {
                return;
            }
            for (var entry : actions.entrySet()) {
                if (entry.getKey().match(event)) {
                    handled = event.getCode();
                    event.consume();
                    entry.getValue().run();
                    return;
                }
            }
        });
        node.addEventFilter(KeyEvent.KEY_TYPED, event -> {
            if (handled != null) {
                event.consume();
            }
        });
        node.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
            if (event.getCode() == handled) {
                handled = null;
                event.consume();
            }
        });
    }
}
