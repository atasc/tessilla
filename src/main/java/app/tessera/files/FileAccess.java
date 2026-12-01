package app.tessera.files;

import org.apache.sshd.client.session.ClientSession;

import java.io.IOException;

/**
 * How to reach the files of a host.
 *
 * @param shell only for SCP: command that starts the shell that handles the files, for example
 *              {@code sudo su -}, or an empty string for the usual one
 */
public record FileAccess(Protocol protocol, String shell) {

    public enum Protocol { SFTP, SCP }

    public static final FileAccess SFTP = new FileAccess(Protocol.SFTP, "");

    public FileAccess {
        protocol = protocol == null ? Protocol.SFTP : protocol;
        shell = oneLine(shell);
    }

    /** Checks a command typed by the user. Another line would be another command. */
    public static String oneLine(String command) {
        var text = command == null ? "" : command.strip();
        if (text.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Il comando deve stare su una sola riga");
        }
        return text;
    }

    /** Opens a new channel on a connection that is already authenticated. */
    public RemoteFiles open(ClientSession session) throws IOException {
        return switch (protocol) {
            case SFTP -> SftpFiles.open(session);
            case SCP -> ShellFiles.open(session, shell);
        };
    }

    /** Opens a channel for commands, which run as the user of the files. */
    public ServerShell openShell(ClientSession session) throws IOException {
        return switch (protocol) {
            case SFTP -> {
                try {
                    yield ShellFiles.openShell(session, "", false);
                } catch (FilesException e) {
                    throw new FilesException("Questo comando ha bisogno di una shell sul server, che non è "
                            + "disponibile. " + e.getMessage(), e);
                }
            }
            case SCP -> ShellFiles.openShell(session, shell, true);
        };
    }
}
