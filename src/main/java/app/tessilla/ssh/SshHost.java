package app.tessilla.ssh;

import app.tessilla.vault.Secret;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

import static app.tessilla.i18n.Texts.tr;

/**
 * Where and how to log in.
 *
 * @param keyFile private key to use instead of the default ones
 * @param secret  saved passphrase with {@link AuthMethod#KEY}, or saved password with
 *                {@link AuthMethod#PASSWORD}; it is tried once, before asking the user
 */
public record SshHost(String host, int port, String user, AuthMethod auth, Optional<Path> keyFile,
                      Optional<Secret> secret) {

    public static final int DEFAULT_PORT = 22;

    private static final Pattern HOST = Pattern.compile("[\\p{L}\\p{N}_][\\p{L}\\p{N}._-]*|[0-9a-fA-F:]+(%[\\w.-]+)?");
    private static final Pattern ADDRESS =
            Pattern.compile("(?:(?<user>[^@\\s]+)@)?(?:\\[(?<v6>[^]]+)]|(?<host>[^:\\s\\[\\]]+))(?::(?<port>\\d{1,5}))?");

    public SshHost {
        host = host.strip().toLowerCase(Locale.ROOT);
        user = user.strip();
        if (!HOST.matcher(host).matches()) {
            throw new IllegalArgumentException(tr("sshHost.badAddress"));
        }
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException(tr("sshHost.portRange"));
        }
        if (user.isEmpty() || user.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            throw new IllegalArgumentException(tr("sshHost.badUser"));
        }
        if (auth == AuthMethod.KEY && keyFile.isEmpty()) {
            throw new IllegalArgumentException(tr("sshHost.chooseKey"));
        }
    }

    public SshHost(String host, int port, String user, AuthMethod auth, Optional<Path> keyFile) {
        this(host, port, user, auth, keyFile, Optional.empty());
    }

    /** Parses {@code [user@]host[:port]}. IPv6 addresses need square brackets. */
    public static SshHost parse(String text, String defaultUser) {
        var match = ADDRESS.matcher(text.strip());
        if (!match.matches()) {
            throw new IllegalArgumentException(tr("sshHost.format"));
        }
        var host = match.group("v6") != null ? match.group("v6") : match.group("host");
        var user = match.group("user") != null ? match.group("user") : defaultUser;
        int port = match.group("port") != null ? Integer.parseInt(match.group("port")) : DEFAULT_PORT;
        return new SshHost(host, port, user, AuthMethod.AUTO, Optional.empty());
    }

    /** The host as written in {@code known_hosts}: the port appears only when it is not the default. */
    public String address() {
        return port == DEFAULT_PORT ? host : "[" + host + "]:" + port;
    }

    /** Text that identifies this login for the user. */
    public String label() {
        return user + "@" + address();
    }
}
