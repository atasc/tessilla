package app.tessilla.terminal;

import app.tessilla.terminal.UserPrompts.Prompt;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import static app.tessilla.i18n.Texts.tr;

/**
 * Asks before opening the first session. The next ones are opened by the user, so they need no
 * confirmation.
 */
public final class ConfirmedFactory implements TerminalSession.Factory {

    private final TerminalSession.Factory factory;
    private final Prompt question;
    private final AtomicBoolean asked = new AtomicBoolean();

    public ConfirmedFactory(TerminalSession.Factory factory, String title, String message, String accept) {
        this.factory = factory;
        question = new Prompt(title, message, List.of(), accept);
    }

    @Override
    public TerminalSession open(int columns, int rows, UserPrompts prompts) throws Exception {
        if (asked.compareAndSet(false, true) && !confirm(prompts)) {
            throw new SessionCancelled(tr("confirmedFactory.notConnected"));
        }
        return factory.open(columns, rows, prompts);
    }

    private boolean confirm(UserPrompts prompts) throws InterruptedException {
        var answer = prompts.ask(question);
        try {
            return answer.get().isPresent();
        } catch (CancellationException | ExecutionException _) {
            return false;
        } finally {
            // Removes the prompt if the pane was closed while waiting.
            answer.cancel(false);
        }
    }

    @Override
    public String title() {
        return factory.title();
    }

    @Override
    public String restartLabel() {
        return factory.restartLabel();
    }

    @Override
    public boolean reconnects() {
        return factory.reconnects();
    }

    @Override
    public String key() {
        return factory.key();
    }
}
