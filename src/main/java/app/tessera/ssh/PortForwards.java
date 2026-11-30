package app.tessera.ssh;

import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.util.net.SshdSocketAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.BindException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Ports forwarded through one connection, which closes them when it ends. Starting and stopping
 * can wait for the server; reading the list never does.
 */
public final class PortForwards {

    /** @param problem why the port is not active, or an empty string */
    public record Status(PortForward forward, String problem) {

        public boolean active() {
            return problem.isEmpty();
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(PortForwards.class);

    private final ClientSession session;
    private final IncomingFilter incoming;
    private volatile List<Status> statuses = List.of();

    PortForwards(ClientSession session, IncomingFilter incoming) {
        this.session = session;
        this.incoming = incoming;
    }

    public List<Status> list() {
        return statuses;
    }

    /** Starts a port, or tries again if it had a problem. A problem does not affect the connection. */
    public synchronized Status start(PortForward forward) {
        for (var status : statuses) {
            if (status.forward().equals(forward) && status.active()) {
                return status;
            }
        }
        Status result;
        try {
            // The server can use the port as soon as it opens, so its target must already be allowed.
            allowTargets(forward);
            open(forward);
            result = new Status(forward, "");
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not forward a port: {}", e.getClass().getSimpleName());
            result = new Status(forward, explain(forward, e));
        }
        var changed = new ArrayList<>(statuses);
        changed.removeIf(status -> status.forward().equals(forward));
        changed.add(result);
        statuses = List.copyOf(changed);
        allowTargets(null);
        return result;
    }

    /** Stops a port and removes it from the list. Connections already open through it may go on. */
    public synchronized void stop(PortForward forward) throws IOException {
        var current = statuses.stream().filter(status -> status.forward().equals(forward)).findFirst();
        if (current.isEmpty()) {
            return;
        }
        if (current.get().active() && session.isOpen()) {
            var bind = new SshdSocketAddress(forward.bindHost(), forward.bindPort());
            switch (forward.kind()) {
                case LOCAL -> session.stopLocalPortForwarding(bind);
                case REMOTE -> session.stopRemotePortForwarding(bind);
                case DYNAMIC -> session.stopDynamicPortForwarding(bind);
            }
        }
        statuses = statuses.stream().filter(status -> !status.forward().equals(forward)).toList();
        allowTargets(null);
    }

    /** Allows only the targets of the active remote ports, and of the one that is opening, if any. */
    private void allowTargets(PortForward opening) {
        var active = statuses.stream().filter(Status::active).map(Status::forward);
        incoming.allowOnly(Stream.concat(active, Stream.ofNullable(opening))
                .filter(forward -> forward.kind() == PortForward.Kind.REMOTE)
                .map(PortForwards::target)
                .collect(Collectors.toSet()));
    }

    private void open(PortForward forward) throws IOException {
        var bind = new SshdSocketAddress(forward.bindHost(), forward.bindPort());
        switch (forward.kind()) {
            case LOCAL -> session.startLocalPortForwarding(bind, target(forward));
            case REMOTE -> session.startRemotePortForwarding(bind, target(forward));
            case DYNAMIC -> session.startDynamicPortForwarding(bind);
        }
    }

    private static SshdSocketAddress target(PortForward forward) {
        return new SshdSocketAddress(forward.targetHost(), forward.targetPort());
    }

    private static String explain(PortForward forward, Exception error) {
        if (forward.kind() == PortForward.Kind.REMOTE) {
            return "Il server non ha aperto la porta: potrebbe essere occupata o non permessa";
        }
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof BindException) {
                return "La porta è occupata o non si può usare su questo computer";
            }
        }
        return "Non è stato possibile aprire la porta";
    }
}
