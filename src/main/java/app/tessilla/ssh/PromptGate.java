package app.tessilla.ssh;

import app.tessilla.terminal.UserPrompts;
import app.tessilla.terminal.UserPrompts.Prompt;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/**
 * Waits for the user's answers and lets another thread stop waiting. Refusing one prompt gives up
 * the whole connection, so no other prompt follows it.
 */
final class PromptGate {

    private final UserPrompts prompts;
    private CompletableFuture<Optional<List<String>>> pending;
    private boolean aborted;

    PromptGate(UserPrompts prompts) {
        this.prompts = prompts;
    }

    /** Blocks until the user answers. Throws if the user refuses or the connection is abandoned. */
    List<String> ask(Prompt prompt) throws SshFailure {
        CompletableFuture<Optional<List<String>>> answer;
        synchronized (this) {
            if (aborted) {
                throw new SshCancelled();
            }
            answer = prompts.ask(prompt);
            pending = answer;
        }
        try {
            var given = answer.get();
            if (given.isPresent()) {
                return given.get();
            }
        } catch (InterruptedException _) {
            answer.cancel(false);
            Thread.currentThread().interrupt();
        } catch (CancellationException | ExecutionException _) {
            // The prompt was removed, which counts as a refusal.
        } finally {
            synchronized (this) {
                pending = null;
            }
        }
        abort();
        throw new SshCancelled();
    }

    synchronized boolean isWaiting() {
        return pending != null;
    }

    /** Removes the current prompt and refuses the next ones. */
    void abort() {
        CompletableFuture<?> current;
        synchronized (this) {
            aborted = true;
            current = pending;
        }
        if (current != null) {
            current.cancel(false);
        }
    }
}
