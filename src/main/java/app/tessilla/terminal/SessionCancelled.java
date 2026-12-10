package app.tessilla.terminal;

import java.io.IOException;

/** The user chose not to open a session. */
public final class SessionCancelled extends IOException implements UserCancellation {

    public SessionCancelled(String message) {
        super(message);
    }
}
