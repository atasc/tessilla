package app.tessilla.ssh;

/** The host did not answer. Trying again at once would most likely end the same way. */
final class SshUnreachable extends SshFailure {

    SshUnreachable(String message, Throwable cause) {
        super(message, cause);
    }
}
