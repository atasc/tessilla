package app.tessera.ssh;

import app.tessera.files.FileAccess;

/**
 * What a terminal needs. Only the connection decides whether it can be shared.
 *
 * @param startCommand command typed in each new terminal, or an empty string
 */
public record SshSetup(ConnectionSpec connection, FileAccess files, String startCommand) {

    public SshSetup {
        startCommand = FileAccess.oneLine(startCommand);
    }

    public static SshSetup of(ConnectionSpec connection) {
        return new SshSetup(connection, FileAccess.SFTP, "");
    }
}
