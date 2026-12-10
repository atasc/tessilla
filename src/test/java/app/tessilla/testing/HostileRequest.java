package app.tessilla.testing;

import org.apache.sshd.client.channel.AbstractClientChannel;
import org.apache.sshd.client.future.DefaultOpenFuture;
import org.apache.sshd.client.future.OpenFuture;
import org.apache.sshd.common.SshConstants;
import org.apache.sshd.common.session.ConnectionService;

import java.io.IOException;
import java.time.Duration;

/**
 * A request that honest servers never send: it asks the client to connect to a service that the
 * user did not forward.
 */
public final class HostileRequest extends AbstractClientChannel {

    private final String kind;
    private final String host;
    private final int port;

    private HostileRequest(String kind, String host, int port) {
        super(kind);
        this.kind = kind;
        this.host = host;
        this.port = port;
    }

    /**
     * Sends the request to the only client of a server. Returns if the client accepts it, and fails
     * if the client refuses it.
     *
     * @param kind {@code direct-tcpip} or {@code forwarded-tcpip}
     */
    public static void send(TestServer server, String kind, String host, int port) throws IOException {
        var session = server.server.getActiveSessions().getFirst();
        var channel = new HostileRequest(kind, host, port);
        session.getService(ConnectionService.class).registerChannel(channel);
        channel.open().verify(Duration.ofSeconds(5));
    }

    @Override
    public synchronized OpenFuture open() throws IOException {
        var window = getLocalWindow();
        openFuture = new DefaultOpenFuture(this, futureLock);
        var buffer = getSession().createBuffer(SshConstants.SSH_MSG_CHANNEL_OPEN, 256);
        buffer.putString(kind);
        buffer.putUInt(getChannelId());
        buffer.putUInt(window.getSize());
        buffer.putUInt(window.getPacketSize());
        buffer.putString(host);
        buffer.putUInt(port);
        buffer.putString("127.0.0.1");
        buffer.putUInt(1);
        writePacket(buffer);
        return openFuture;
    }

    @Override
    protected void doOpen() {
        // Nothing to exchange: what matters is whether the client accepts.
    }
}
