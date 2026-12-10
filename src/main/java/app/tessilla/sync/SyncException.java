package app.tessilla.sync;

import java.io.IOException;

/** A problem with a message meant for the user. */
final class SyncException extends IOException {

    enum Kind {
        /** Trying again later may work. */
        TEMPORARY,
        /** Trying again with the same password could lock the account. */
        REFUSED,
        /** Someone else changed the file in the meantime. */
        CHANGED
    }

    private final Kind kind;

    SyncException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    Kind kind() {
        return kind;
    }
}
