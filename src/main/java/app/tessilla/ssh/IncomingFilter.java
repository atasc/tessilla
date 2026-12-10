package app.tessilla.ssh;

import org.apache.sshd.common.session.Session;
import org.apache.sshd.common.util.net.SshdSocketAddress;
import org.apache.sshd.server.forward.ForwardingFilter;

import java.util.Set;

/**
 * Decides what a server can reach through this computer: only the targets of the remote ports that
 * the user forwards. Everything else is refused, because a hostile server could otherwise use the
 * connection to reach other services.
 */
final class IncomingFilter implements ForwardingFilter {

    private volatile Set<SshdSocketAddress> targets = Set.of();

    void allowOnly(Set<SshdSocketAddress> newTargets) {
        targets = Set.copyOf(newTargets);
    }

    /** A direct request lets the server choose the address, so it is always refused. */
    @Override
    public boolean canConnect(Type type, SshdSocketAddress address, Session session) {
        return type == Type.Forwarded && targets.contains(address);
    }

    @Override
    public boolean canListen(SshdSocketAddress address, Session session) {
        return false;
    }

    @Override
    public boolean canForwardAgent(Session session, String requestType) {
        return false;
    }

    @Override
    public boolean canForwardX11(Session session, String requestType) {
        return false;
    }
}
