package app.tessera.ssh;

import app.tessera.terminal.UserPrompts;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.util.net.SshdSocketAddress;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;

/** An authenticated connection to the destination of a route, with the hops it depends on. */
final class SshConnection implements AutoCloseable {

    private static final String LOOPBACK = "127.0.0.1";

    /** Last hop first, so that each one is closed before the one that carries it. */
    private final Deque<SshHop> hops = new ArrayDeque<>();

    private SshConnection() {
    }

    /** Opens the route. If interrupted, it removes any prompt, frees every resource and fails. */
    static SshConnection open(SshRoute route, SshEnvironment environment, UserPrompts userPrompts)
            throws IOException {
        var prompts = new PromptGate(userPrompts);
        var connection = new SshConnection();
        try {
            var address = route.destination().host();
            int port = route.destination().port();
            if (route.jump().isPresent()) {
                var jump = route.jump().get();
                connection.hops.push(SshHop.open(jump, jump.host(), jump.port(), environment, prompts));
                // The tunnel listens on this computer only. The destination still verifies its own key and login.
                port = connection.session()
                        .startLocalPortForwarding(new SshdSocketAddress(LOOPBACK, 0),
                                new SshdSocketAddress(address, port))
                        .getPort();
                address = LOOPBACK;
            }
            connection.hops.push(SshHop.open(route.destination(), address, port, environment, prompts));
            return connection;
        } catch (IOException | RuntimeException e) {
            prompts.abort();
            connection.close();
            throw e;
        }
    }

    ClientSession session() {
        return hops.element().session();
    }

    @Override
    public void close() {
        hops.forEach(SshHop::close);
    }
}
