package app.tessilla.vault;

import java.security.MessageDigest;

import static java.nio.charset.StandardCharsets.UTF_8;

/** A password or passphrase that cannot end up in a log by accident. */
public final class Secret {

    private final String value;

    public Secret(String value) {
        this.value = value;
    }

    /** The real value. Use it only where it is needed, and never in a message. */
    public String reveal() {
        return value;
    }

    public boolean isEmpty() {
        return value.isEmpty();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Secret secret
                && MessageDigest.isEqual(value.getBytes(UTF_8), secret.value.getBytes(UTF_8));
    }

    /** Constant, so that not even the hash reveals anything. */
    @Override
    public int hashCode() {
        return 0;
    }

    @Override
    public String toString() {
        return "[secret]";
    }
}
