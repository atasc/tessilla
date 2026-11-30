package app.tessera.ssh;

import app.tessera.terminal.UserPrompts;
import app.tessera.terminal.UserPrompts.Prompt;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/** Waits for the user's answers and lets another thread stop waiting. */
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
                throw cancelled();
            }
            answer = prompts.ask(prompt);
            pending = answer;
        }
        try {
            return answer.get().orElseThrow(PromptGate::cancelled);
        } catch (InterruptedException _) {
            answer.cancel(false);
            Thread.currentThread().interrupt();
            throw cancelled();
        } catch (CancellationException | ExecutionException _) {
            throw cancelled();
        } finally {
            synchronized (this) {
                pending = null;
            }
        }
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

    private static SshFailure cancelled() {
        return new SshFailure("Connessione annullata");
    }
}
