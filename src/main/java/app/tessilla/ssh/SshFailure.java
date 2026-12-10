package app.tessilla.ssh;

import java.io.IOException;

/** A connection problem with a message meant for the user. */
public sealed class SshFailure extends IOException permits HostKeyChanged, SshCancelled, SshUnreachable {

    public SshFailure(String message) {
        super(message);
    }

    public SshFailure(String message, Throwable cause) {
        super(message, cause);
    }
}
