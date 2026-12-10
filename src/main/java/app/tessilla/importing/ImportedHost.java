package app.tessilla.importing;

import app.tessilla.settings.TerminalColors;
import app.tessilla.ssh.AuthMethod;
import app.tessilla.ssh.PortForward;
import app.tessilla.vault.Secret;

import java.util.List;
import java.util.Optional;

/**
 * A host found in another program, not saved yet.
 *
 * @param key      identifies the host in its source
 * @param jumpKey  key of the host to go through, or an empty string
 * @param reuse    whether terminals can share the connection
 * @param password password found in the source, if any
 * @param colors   color scheme of its terminals, if it has its own
 * @param notes    what could not be imported exactly
 */
public record ImportedHost(String key, String name, String group, String host, int port, String user,
                           AuthMethod auth, String keyFile, String jumpKey, List<PortForward> forwards,
                           boolean reuse, Optional<Secret> password, Optional<TerminalColors> colors,
                           List<String> notes) {

    public ImportedHost {
        forwards = List.copyOf(forwards);
        notes = List.copyOf(notes);
    }
}
