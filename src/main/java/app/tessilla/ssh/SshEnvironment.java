package app.tessilla.ssh;

import app.tessilla.storage.UserDirectories;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Local resources shared by SSH connections.
 *
 * @param agentSocket socket of a running agent
 * @param connections connections that terminals can share
 * @param defaultKeys keys tried in automatic mode; the ones protected by a passphrase are skipped
 */
public record SshEnvironment(KnownHosts knownHosts, Optional<Path> agentSocket, List<Path> defaultKeys,
                             ConnectionPool connections) {

    public SshEnvironment(KnownHosts knownHosts, Optional<Path> agentSocket, List<Path> defaultKeys) {
        this(knownHosts, agentSocket, defaultKeys, new ConnectionPool());
    }

    /** Uses the same files and agent as OpenSSH. */
    public static SshEnvironment ofUser() {
        var directory = UserDirectories.home().resolve(".ssh");
        var socket = Optional.ofNullable(System.getenv("SSH_AUTH_SOCK")).filter(path -> !path.isBlank()).map(Path::of);
        return new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of(Path.of("/etc/ssh/ssh_known_hosts"))),
                socket,
                Stream.of("id_ed25519", "id_ecdsa", "id_rsa").map(directory::resolve).toList());
    }
}
