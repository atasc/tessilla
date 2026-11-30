package app.tessera.terminal;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Asks the user for what a session needs to open. Can be called from any thread. */
@FunctionalInterface
public interface UserPrompts {

    /**
     * Shows a prompt. The result holds one answer per field, or is empty if the user refuses.
     * Cancelling the future removes the prompt; the future is cancelled if the pane closes.
     */
    CompletableFuture<Optional<List<String>>> ask(Prompt prompt);

    /**
     * @param accept  label of the button that accepts; without fields the prompt is a confirmation
     * @param command command that the user can copy to run elsewhere, or an empty string
     */
    record Prompt(String title, String message, List<Field> fields, String accept, String command) {

        public Prompt(String title, String message, List<Field> fields, String accept) {
            this(title, message, fields, accept, "");
        }

        public Prompt {
            fields = List.copyOf(fields);
        }
    }

    record Field(String label, boolean secret) {
    }
}
