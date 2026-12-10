package app.tessilla.profile;

import app.tessilla.files.FileAccess;
import app.tessilla.settings.TerminalColors;
import app.tessilla.ssh.AuthMethod;
import app.tessilla.ssh.PortForward;
import app.tessilla.ssh.SshHost;
import app.tessilla.storage.UserDirectories;
import app.tessilla.vault.Credential;
import app.tessilla.vault.Credential.KeyCredential;
import app.tessilla.vault.Credential.PasswordCredential;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static app.tessilla.i18n.Texts.tr;

/**
 * A saved SSH host. It never contains passwords or passphrases: those are in the vault.
 *
 * @param group   name of the group, or an empty string
 * @param keyFile path of the private key, or an empty string; it can start with {@code ~/}
 * @param jump    profile of the host to go through, or null
 * @param forwards   ports opened with the connection
 * @param reuse      whether terminals can share the connection; never null
 * @param files      how to reach the files of the host; never null
 * @param startCommand command typed in each new terminal, or an empty string
 * @param credential credential in the vault, or null. When present, it replaces {@code user},
 *                   {@code auth} and {@code keyFile}, which are not used
 * @param colors     color scheme of its terminals in both themes, or null for the one in the settings.
 *                   It is a whole copy. When it is null it is not saved, so that older versions, which
 *                   do not know it, can still read the hosts
 * @param sudoPassword whether its terminals offer to type the saved password when sudo asks for it; see
 *                     {@link #offersSudoPassword()}. Only {@code false} is kept: the default is null, which
 *                     is not saved, for the same reason as {@code colors}
 */
public record HostProfile(UUID id, String name, String group, String host, int port, String user,
                          AuthMethod auth, String keyFile, UUID jump, UUID credential,
                          List<PortForward> forwards, Boolean reuse, FileAccess files, String startCommand,
                          @JsonInclude(JsonInclude.Include.NON_NULL) TerminalColors colors,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Boolean sudoPassword) {

    /** A host that offers its saved password to sudo. */
    public HostProfile(UUID id, String name, String group, String host, int port, String user,
                       AuthMethod auth, String keyFile, UUID jump, UUID credential,
                       List<PortForward> forwards, Boolean reuse, FileAccess files, String startCommand,
                       TerminalColors colors) {
        this(id, name, group, host, port, user, auth, keyFile, jump, credential, forwards, reuse, files,
                startCommand, colors, null);
    }

    /** A host without forwarded ports, whose terminals share their connection. */
    public HostProfile(UUID id, String name, String group, String host, int port, String user,
                       AuthMethod auth, String keyFile, UUID jump, UUID credential) {
        this(id, name, group, host, port, user, auth, keyFile, jump, credential, List.of(), true);
    }

    /** A host that uses SFTP and has no initial command and no colors of its own. */
    public HostProfile(UUID id, String name, String group, String host, int port, String user,
                       AuthMethod auth, String keyFile, UUID jump, UUID credential,
                       List<PortForward> forwards, Boolean reuse) {
        this(id, name, group, host, port, user, auth, keyFile, jump, credential, forwards, reuse,
                FileAccess.SFTP, "", null);
    }

    public HostProfile {
        if (id == null || auth == null) {
            throw new IllegalArgumentException(tr("hostProfile.incomplete"));
        }
        name = text(name);
        group = text(group);
        host = text(host);
        user = text(user);
        keyFile = text(keyFile);
        // These are missing in files saved by older versions.
        forwards = forwards == null ? List.of() : List.copyOf(forwards);
        reuse = reuse == null || reuse;
        files = files == null ? FileAccess.SFTP : files;
        startCommand = FileAccess.oneLine(startCommand);
        sudoPassword = Boolean.FALSE.equals(sudoPassword) ? Boolean.FALSE : null;
        if (new HashSet<>(forwards).size() < forwards.size()) {
            throw new IllegalArgumentException(tr("hostProfile.repeatedPort"));
        }
        if (name.isEmpty()) {
            throw new IllegalArgumentException(tr("hostProfile.nameMissing"));
        }
        if (id.equals(jump)) {
            throw new IllegalArgumentException(tr("hostProfile.ownJump"));
        }
        if (credential == null) {
            login(host, port, user, auth, keyFile);
        } else {
            // Checks the address. The login comes from the vault.
            new SshHost(host, port, "credential", AuthMethod.AUTO, Optional.empty());
        }
    }

    /** The same host, which logs in with a credential of the vault. */
    public HostProfile withCredential(UUID newCredential) {
        return new HostProfile(id, name, group, host, port, user, auth, keyFile, jump, newCredential, forwards,
                reuse, files, startCommand, colors, sudoPassword);
    }

    /** A different host with the same settings. */
    HostProfile copy(String newName) {
        return new HostProfile(UUID.randomUUID(), newName, group, host, port, user, auth, keyFile, jump,
                credential, forwards, reuse, files, startCommand, colors, sudoPassword);
    }

    /**
     * The hosts by group, keeping the order they come in, so that a list already sorted by group
     * stays sorted. Upper and lower case are the same group, as in the list of the hosts, and the
     * first host of a group is the one whose {@link #group()} gives the name to show. The hosts
     * without a group are together under an empty key.
     */
    public static Map<String, List<HostProfile>> byGroup(List<HostProfile> hosts) {
        var groups = new LinkedHashMap<String, List<HostProfile>>();
        hosts.forEach(host -> groups
                .computeIfAbsent(host.group().toLowerCase(Locale.ROOT), _ -> new ArrayList<>()).add(host));
        return groups;
    }

    /** Whether its terminals offer to type the saved password when sudo asks for it. On by default. */
    public boolean offersSudoPassword() {
        return sudoPassword == null;
    }

    /** The address, with the user when it does not depend on the vault. */
    public String label() {
        return credential == null
                ? toSshHost().label()
                : new SshHost(host, port, "credential", AuthMethod.AUTO, Optional.empty()).address();
    }

    /** The host with its own login. Only for profiles without a credential. */
    public SshHost toSshHost() {
        if (credential != null) {
            throw new IllegalStateException("This host needs its credential");
        }
        return login(host, port, user, auth, keyFile);
    }

    /** The host with the login of its credential. */
    public SshHost toSshHost(Credential login) {
        if (!login.id().equals(credential)) {
            throw new IllegalArgumentException("This credential belongs to other hosts");
        }
        return switch (login) {
            case PasswordCredential(_, _, var name, var password) -> new SshHost(
                    host, port, name, AuthMethod.PASSWORD, Optional.empty(), Optional.of(password));
            case KeyCredential(_, _, var name, var file, var passphrase) -> new SshHost(
                    host, port, name, AuthMethod.KEY, Optional.of(path(file)), Optional.of(passphrase));
        };
    }

    private static SshHost login(String host, int port, String user, AuthMethod auth, String keyFile) {
        return new SshHost(host, port, user, auth, keyFile.isEmpty() ? Optional.empty() : Optional.of(path(keyFile)));
    }

    private static Path path(String text) {
        return Path.of(UserDirectories.expandTilde(text));
    }

    private static String text(String value) {
        return value == null ? "" : value.strip();
    }
}
