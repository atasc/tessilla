package app.tessilla.terminal;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Asks the user for what a session needs to open. Can be called from any thread.
 */
@FunctionalInterface
public interface UserPrompts {

  /**
   * The answer when the user chooses the {@linkplain Prompt#alternative() other way} of a prompt.
   * No field can hold it.
   */
  List<String> ALTERNATIVE = List.of("\u0000alternative");

  /**
   * Shows a prompt. The result holds one answer per field, or is empty if the user refuses.
   * Cancelling the future removes the prompt; the future is cancelled if the pane closes.
   */
  CompletableFuture<Optional<List<String>>> ask(Prompt prompt);

  /**
   * @param accept  label of the button that accepts; without fields the prompt is a confirmation
   * @param command command that the user can copy to run elsewhere, or an empty string
   * @param finger      what a finger on the fingerprint reader does instead, shown under the fields with
   *                    its icon; an empty string if it does nothing
   * @param alternative label of a button for another way out, answered with {@link #ALTERNATIVE};
   *                    an empty string if there is none
   */
  record Prompt(String title, String message, List<Field> fields, String accept, String command, String finger,
                String alternative) {

    public Prompt(String title, String message, List<Field> fields, String accept) {
      this(title, message, fields, accept, "");
    }

    public Prompt(String title, String message, List<Field> fields, String accept, String command) {
      this(title, message, fields, accept, command, "", "");
    }

    /**
     * The same question, which a finger can also answer.
     */
    public Prompt withFinger(String text) {
      return new Prompt(title, message, fields, accept, command, text, alternative);
    }

    /**
     * The same question, with a button for another way out.
     */
    public Prompt withAlternative(String label) {
      return new Prompt(title, message, fields, accept, command, finger, label);
    }

    public Prompt {
      fields = List.copyOf(fields);
    }
  }

  record Field(String label, boolean secret) {
  }
}
