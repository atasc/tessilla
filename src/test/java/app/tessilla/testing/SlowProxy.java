package app.tessilla.testing;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;

/** Forwards connections to a local port like a distant network: data arrives later, but not more slowly. */
public final class SlowProxy implements AutoCloseable {

    private record Piece(long arrival, byte[] bytes) {
    }

    private final ServerSocket listener = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private final int target;
    private final long delay;

    /** @param delay milliseconds in each direction */
    public SlowProxy(int target, long delay) throws IOException {
        this.target = target;
        this.delay = delay * 1_000_000;
        Thread.ofVirtual().start(this::accept);
    }

    public int port() {
        return listener.getLocalPort();
    }

    private void accept() {
        try {
            while (true) {
                var client = listener.accept();
                var server = new Socket(InetAddress.getLoopbackAddress(), target);
                sockets.addAll(List.of(client, server));
                for (var socket : List.of(client, server)) {
                    socket.setTcpNoDelay(true);
                }
                forward(client, server);
                forward(server, client);
            }
        } catch (IOException _) {
            // Closed.
        }
    }

    private void forward(Socket from, Socket to) {
        var pieces = new LinkedBlockingQueue<Piece>();
        Thread.ofVirtual().start(() -> read(from, pieces));
        Thread.ofVirtual().start(() -> write(pieces, to));
    }

    private void read(Socket from, BlockingQueue<Piece> pieces) {
        var buffer = new byte[8192];
        try {
            for (int count = from.getInputStream().read(buffer); count >= 0; count = from.getInputStream().read(buffer)) {
                pieces.add(new Piece(System.nanoTime() + delay, java.util.Arrays.copyOf(buffer, count)));
            }
        } catch (IOException _) {
            // Closed.
        }
        // Without data, it is the end.
        pieces.add(new Piece(System.nanoTime() + delay, new byte[0]));
    }

    private static void write(BlockingQueue<Piece> pieces, Socket to) {
        try (to) {
            for (var piece = pieces.take(); piece.bytes().length > 0; piece = pieces.take()) {
                long wait = piece.arrival() - System.nanoTime();
                if (wait > 0) {
                    Thread.sleep(java.time.Duration.ofNanos(wait));
                }
                to.getOutputStream().write(piece.bytes());
            }
        } catch (IOException | InterruptedException _) {
            // Closed.
        }
    }

    @Override
    public void close() throws IOException {
        listener.close();
        for (var socket : sockets) {
            socket.close();
        }
    }
}
