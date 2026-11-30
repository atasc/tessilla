package app.tessera.ssh;

import java.io.IOException;

/** A connection problem with a message meant for the user. */
public final class SshFailure extends IOException {

    public SshFailure(String message) {
        super(message);
    }

    public SshFailure(String message, Throwable cause) {
        super(message, cause);
    }
}
