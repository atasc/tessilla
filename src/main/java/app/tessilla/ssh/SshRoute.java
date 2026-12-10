package app.tessilla.ssh;

import java.util.Optional;

/** A host and the optional host to go through. Each one has its own keys and credentials. */
public record SshRoute(SshHost destination, Optional<SshHost> jump) {

    public static SshRoute direct(SshHost destination) {
        return new SshRoute(destination, Optional.empty());
    }
}
