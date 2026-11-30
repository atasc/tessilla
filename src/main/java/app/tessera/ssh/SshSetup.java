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

    /** Identifies the server and the user that the files belong to, without secrets. */
    String fileId() {
        var route = connection.route();
        return route.destination().label() + route.jump().map(jump -> " via " + jump.label()).orElse("")
                + (files.protocol() == FileAccess.Protocol.SCP ? " shell " + files.shell() : "");
    }

    public static SshSetup of(ConnectionSpec connection) {
        return new SshSetup(connection, FileAccess.SFTP, "");
    }
}
