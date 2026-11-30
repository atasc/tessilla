package app.tessera.ssh;

import app.tessera.terminal.UserCancellation;

/** The user gave up connecting, or closed the pane. */
public final class SshCancelled extends SshFailure implements UserCancellation {

    public SshCancelled() {
        super("Connessione annullata");
    }
}
