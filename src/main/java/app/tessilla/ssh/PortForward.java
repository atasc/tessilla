package app.tessilla.ssh;

import java.util.regex.Pattern;

import static app.tessilla.i18n.Texts.tr;

/**
 * A port to forward through a connection.
 *
 * @param bindHost   address that listens: on this computer, or on the server for {@link Kind#REMOTE}
 * @param targetHost where connections go, seen from the other side; empty for {@link Kind#DYNAMIC}
 */
public record PortForward(Kind kind, String bindHost, int bindPort, String targetHost, int targetPort) {

    public enum Kind {
        /** A local port reaches a service through the server. */
        LOCAL,
        /** A port on the server reaches a service through this computer. */
        REMOTE,
        /** A local SOCKS proxy. */
        DYNAMIC
    }

    public static final String LOOPBACK = "127.0.0.1";

    private static final Pattern ADDRESS = Pattern.compile("[\\p{L}\\p{N}_.:%*-]+");

    public PortForward {
        if (kind == null) {
            throw new IllegalArgumentException(tr("portForward.chooseKind"));
        }
        bindHost = bindHost == null || bindHost.isBlank() ? LOOPBACK : bindHost.strip();
        checkAddress(bindHost);
        checkPort(bindPort);
        if (kind == Kind.DYNAMIC) {
            targetHost = "";
            targetPort = 0;
        } else {
            targetHost = targetHost == null ? "" : targetHost.strip();
            checkAddress(targetHost);
            checkPort(targetPort);
        }
    }

    /**
     * Whether other computers may be able to use the port. The name does not start with "is" or
     * "get", because Jackson would save the result as a property.
     */
    public boolean reachableByOthers() {
        return !bindHost.equals(LOOPBACK) && !bindHost.equals("::1") && !bindHost.equalsIgnoreCase("localhost");
    }

    /** Text for the user. */
    public String label() {
        var bind = address(bindHost, bindPort);
        return switch (kind) {
            case LOCAL -> tr("portForward.local", bind, address(targetHost, targetPort));
            case REMOTE -> tr("portForward.remote", bind, address(targetHost, targetPort));
            case DYNAMIC -> "SOCKS " + bind;
        };
    }

    private static String address(String host, int port) {
        return (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
    }

    private static void checkAddress(String address) {
        if (!ADDRESS.matcher(address).matches() || address.startsWith("-")) {
            throw new IllegalArgumentException(tr("portForward.badAddress"));
        }
    }

    private static void checkPort(int port) {
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException(tr("portForward.portRange"));
        }
    }
}
