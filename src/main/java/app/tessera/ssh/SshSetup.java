package app.tessera.ssh;

import app.tessera.files.FileAccess;
import app.tessera.files.FileNames;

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

    /** Start of the URLs of the files. It has no password, and does not say which hosts to go through. */
    String fileUrl() {
        var host = connection.route().destination();
        return (files.protocol() == FileAccess.Protocol.SCP ? "scp://" : "sftp://") + FileNames.encode(host.user())
                + "@" + (host.host().indexOf(':') < 0 ? host.host() : "[" + host.host().replace("%", "%25") + "]")
                + (host.port() == SshHost.DEFAULT_PORT ? "" : ":" + host.port());
    }

    public static SshSetup of(ConnectionSpec connection) {
        return new SshSetup(connection, FileAccess.SFTP, "");
    }
}
