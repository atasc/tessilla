package app.tessilla.testing;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;

/**
 * An address on this computer that never answers, like a host that is off. Its queue is full and
 * nobody empties it, so Linux ignores new connections instead of refusing them.
 */
public final class SilentHost implements AutoCloseable {

    private static final int MAX_QUEUE = 10;

    private final ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
    private final List<Socket> waiting = new ArrayList<>();

    public SilentHost() throws IOException {
        for (int i = 0; i < MAX_QUEUE; i++) {
            var socket = new Socket();
            waiting.add(socket);
            try {
                socket.connect(server.getLocalSocketAddress(), 300);
            } catch (SocketTimeoutException _) {
                return;
            }
        }
        close();
        throw new IOException("The queue never became full");
    }

    public int port() {
        return server.getLocalPort();
    }

    @Override
    public void close() throws IOException {
        for (var socket : waiting) {
            socket.close();
        }
        server.close();
    }
}
