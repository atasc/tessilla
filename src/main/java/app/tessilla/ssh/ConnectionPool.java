package app.tessilla.ssh;

import app.tessilla.terminal.UserPrompts;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Shares connections among terminals. A connection is closed when its last terminal releases it.
 * Thread-safe; only {@link #acquire} waits for the server or for the user.
 */
public final class ConnectionPool {

    /** The connections with the same specification. It exists only while something uses it. */
    private static final class Slot {

        /** Held while connecting, so that terminals opened together log in only once. */
        private final ReentrantLock connecting = new ReentrantLock();
        private final List<Shared> connections = new ArrayList<>();
        private int callers;
        /** Attempts that ended because the host was not reachable, and the last of those problems. */
        private int unreachable;
        private SshUnreachable problem;
    }

    private static final class Shared {

        private final SshConnection connection;
        private int leases = 1;
        /** Whether the server refused another channel. Reset when a terminal releases the connection. */
        private boolean full;

        private Shared(SshConnection connection) {
            this.connection = connection;
        }
    }

    /** The right to use a connection until it is released. */
    final class Lease {

        private final ConnectionSpec spec;
        private final Shared shared;
        private final boolean reused;
        private final AtomicBoolean released = new AtomicBoolean();

        private Lease(ConnectionSpec spec, Shared shared, boolean reused) {
            this.spec = spec;
            this.shared = shared;
            this.reused = reused;
        }

        SshConnection connection() {
            return shared.connection;
        }

        /** Whether the connection was already open. */
        boolean reused() {
            return reused;
        }

        /** Keeps new terminals away from this connection, until a place becomes free. */
        void markFull() {
            synchronized (ConnectionPool.this) {
                shared.full = true;
            }
        }

        /** Does not wait: if this was the last lease, the connection is closed on another thread. */
        void release() {
            if (released.compareAndSet(false, true)) {
                ConnectionPool.this.release(spec, shared);
            }
        }
    }

    private final Map<ConnectionSpec, Slot> slots = new HashMap<>();

    /**
     * Returns an open connection, or opens one. If another terminal is already connecting, waits for
     * it. If that attempt finds that the host is not reachable, this one fails too: otherwise, each
     * terminal would wait in turn for a host that is off. If it fails for another reason, or is
     * cancelled, this one connects by itself.
     */
    Lease acquire(ConnectionSpec spec, SshEnvironment environment, UserPrompts prompts) throws IOException {
        if (!spec.shared()) {
            return new Lease(spec, new Shared(SshConnection.open(spec, environment, prompts)), false);
        }
        Slot slot;
        int unreachable;
        synchronized (this) {
            slot = slots.computeIfAbsent(spec, _ -> new Slot());
            slot.callers++;
            unreachable = slot.unreachable;
        }
        try {
            slot.connecting.lockInterruptibly();
            try {
                var available = reuse(slot);
                if (available != null) {
                    return new Lease(spec, available, true);
                }
                checkReachable(slot, unreachable);
                var opened = new Shared(open(slot, spec, environment, prompts));
                synchronized (this) {
                    slot.connections.add(opened);
                }
                return new Lease(spec, opened, false);
            } finally {
                slot.connecting.unlock();
            }
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            throw new SshCancelled();
        } finally {
            synchronized (this) {
                slot.callers--;
                removeIfUnused(spec, slot);
            }
        }
    }

    /** Fails if an attempt made while this caller was waiting did not reach the host. */
    private synchronized void checkReachable(Slot slot, int unreachableBefore) throws SshUnreachable {
        if (slot.unreachable != unreachableBefore) {
            throw new SshUnreachable(slot.problem.getMessage(), slot.problem);
        }
    }

    private SshConnection open(Slot slot, ConnectionSpec spec, SshEnvironment environment, UserPrompts prompts)
            throws IOException {
        try {
            return SshConnection.open(spec, environment, prompts);
        } catch (SshUnreachable e) {
            synchronized (this) {
                slot.unreachable++;
                slot.problem = e;
            }
            throw e;
        }
    }

    private synchronized Shared reuse(Slot slot) {
        for (var shared : slot.connections) {
            if (!shared.full && shared.connection.isOpen()) {
                shared.leases++;
                return shared;
            }
        }
        return null;
    }

    private void release(ConnectionSpec spec, Shared shared) {
        synchronized (this) {
            shared.full = false;
            if (--shared.leases > 0) {
                return;
            }
            var slot = slots.get(spec);
            if (slot != null && slot.connections.remove(shared)) {
                removeIfUnused(spec, slot);
            }
        }
        // Never a daemon, which it could inherit, so Tessilla waits for it before it ends.
        Thread.ofPlatform().daemon(false).name("ssh-close").start(shared.connection::close);
    }

    /** Forgets the specification too, because it can contain a password. */
    private void removeIfUnused(ConnectionSpec spec, Slot slot) {
        if (slot.callers == 0 && slot.connections.isEmpty()) {
            slots.remove(spec, slot);
        }
    }

    /** For tests: nothing may be remembered when no connection is open. */
    synchronized boolean isEmpty() {
        return slots.isEmpty();
    }
}
