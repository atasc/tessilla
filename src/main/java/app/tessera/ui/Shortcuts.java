package app.tessera.ui;

import app.tessera.settings.Command;
import app.tessera.settings.Shortcut;
import javafx.scene.Node;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Runs commands from their shortcuts before the terminal sees any part of them. */
final class Shortcuts {

    private final Map<Command, Runnable> actions = new EnumMap<>(Command.class);
    private Map<Command, Shortcut> shortcuts = Map.of();
    private KeyCode handled;

    void register(Command command, Runnable action) {
        actions.put(command, action);
    }

    void setShortcuts(Map<Command, Shortcut> newShortcuts) {
        shortcuts = Map.copyOf(newShortcuts);
    }

    void install(Node node, BooleanSupplier enabled) {
        node.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            handled = null;
            if (!enabled.getAsBoolean()) {
                return;
            }
            for (var entry : shortcuts.entrySet()) {
                var action = actions.get(entry.getKey());
                if (action != null && entry.getValue().matches(event)) {
                    handled = event.getCode();
                    event.consume();
                    action.run();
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
