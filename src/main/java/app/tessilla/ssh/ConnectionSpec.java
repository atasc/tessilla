package app.tessilla.ssh;

import java.util.List;

/**
 * Everything that makes a connection different from another. Only equal connections are shared, so
 * a changed password, for example, is always used for a new login.
 *
 * @param shared whether terminals can share the connection
 */
public record ConnectionSpec(SshRoute route, List<PortForward> forwards, boolean shared) {

    public ConnectionSpec {
        forwards = List.copyOf(forwards);
    }

    public static ConnectionSpec shared(SshRoute route) {
        return new ConnectionSpec(route, List.of(), true);
    }

    public static ConnectionSpec separate(SshRoute route) {
        return new ConnectionSpec(route, List.of(), false);
    }
}
