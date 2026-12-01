package app.tessera.ssh;

import app.tessera.terminal.UserCancellation;

import static app.tessera.i18n.Texts.tr;

/** The user gave up connecting, or closed the pane. */
public final class SshCancelled extends SshFailure implements UserCancellation {

    public SshCancelled() {
        super(tr("sshCancelled.message"));
    }
}
