package app.tessera.profile;

import app.tessera.ssh.AuthMethod;
import app.tessera.ssh.SshHost;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/**
 * A saved SSH host. It never contains passwords or passphrases.
 *
 * @param group   name of the group, or an empty string
 * @param keyFile path of the private key, or an empty string; it can start with {@code ~/}
 * @param jump    profile of the host to go through, or null
 */
public record HostProfile(UUID id, String name, String group, String host, int port, String user,
                          AuthMethod auth, String keyFile, UUID jump) {

    public HostProfile {
        if (id == null || auth == null) {
            throw new IllegalArgumentException("Profilo incompleto");
        }
        name = text(name);
        group = text(group);
        host = text(host);
        user = text(user);
        keyFile = text(keyFile);
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Scrivi un nome per l'host");
        }
        if (id.equals(jump)) {
            throw new IllegalArgumentException("Un host non può essere il jump host di se stesso");
        }
        toSshHost(host, port, user, auth, keyFile);
    }

    public SshHost toSshHost() {
        return toSshHost(host, port, user, auth, keyFile);
    }

    private static SshHost toSshHost(String host, int port, String user, AuthMethod auth, String keyFile) {
        return new SshHost(host, port, user, auth, keyFile.isEmpty() ? Optional.empty() : Optional.of(path(keyFile)));
    }

    private static Path path(String text) {
        return text.startsWith("~/")
                ? Path.of(System.getProperty("user.home"), text.substring(2))
                : Path.of(text);
    }

    private static String text(String value) {
        return value == null ? "" : value.strip();
    }
}
