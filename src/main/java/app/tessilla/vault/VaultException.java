package app.tessilla.vault;

import java.io.IOException;

/** A vault problem with a message meant for the user. It never contains secrets. */
public final class VaultException extends IOException {

    VaultException(String message) {
        super(message);
    }
}
