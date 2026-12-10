package app.tessilla.ssh;

import app.tessilla.files.FileAccess;
import app.tessilla.files.FileSource;
import app.tessilla.files.RemoteFiles;
import app.tessilla.files.ServerShell;
import app.tessilla.terminal.UserPrompts;
import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.channel.ClientChannelEvent;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.EnumSet;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * A connection without a terminal, for programs that run commands and handle files by themselves. It
 * shares the connections of the terminals, like another terminal would.
 */
public final class SshSession implements AutoCloseable {

    private final ConnectionPool.Lease lease;
    private final SshSetup setup;
    private final AtomicBoolean closed = new AtomicBoolean();

    private SshSession(ConnectionPool.Lease lease, SshSetup setup) {
        this.lease = lease;
        this.setup = setup;
    }

    /** Connects, or uses a connection that is already open. It may ask the user, so call it on a background thread. */
    public static SshSession open(SshSetup setup, SshEnvironment environment, UserPrompts prompts) throws IOException {
        return new SshSession(environment.connections().acquire(setup.connection(), environment, prompts), setup);
    }

    /** The login, without secrets. */
    public String label() {
        var route = setup.connection().route();
        return route.destination().label() + route.jump().map(jump -> " via " + jump.label()).orElse("");
    }

    public boolean isOpen() {
        return !closed.get() && lease.connection().isOpen();
    }

    /**
     * What a command wrote, and how it ended.
     *
     * @param status   exit code, or empty if it did not end in time or the server did not say
     * @param timedOut whether it was stopped because it took too long
     * @param truncated whether some output was left out because there was too much
     */
    public record Result(String output, String errors, OptionalInt status, boolean timedOut, boolean truncated) {
    }

    /**
     * Runs a command without a terminal, and waits for it.
     *
     * @param input    sent to the command, which then sees the end of its input
     * @param maxBytes most bytes kept of each of the two outputs
     */
    public Result run(String command, String input, Duration timeout, int maxBytes) throws IOException {
        var output = new LimitedOutput(maxBytes);
        var errors = new LimitedOutput(maxBytes);
        try (ChannelExec channel = lease.connection().session().createExecChannel(command)) {
            channel.setIn(new ByteArrayInputStream(input.getBytes(UTF_8)));
            channel.setOut(output);
            channel.setErr(errors);
            channel.open().verify(SshHop.ANSWER_TIMEOUT);
            var events = channel.waitFor(EnumSet.of(ClientChannelEvent.CLOSED, ClientChannelEvent.EXIT_STATUS),
                    timeout);
            boolean timedOut = events.contains(ClientChannelEvent.TIMEOUT);
            if (!timedOut && !events.contains(ClientChannelEvent.CLOSED)) {
                // The rest of the output can arrive after the exit code.
                channel.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), Duration.ofSeconds(5));
            }
            var status = channel.getExitStatus();
            return new Result(output.text(), errors.text(),
                    status == null ? OptionalInt.empty() : OptionalInt.of(status), timedOut,
                    output.truncated() || errors.truncated());
        }
    }

    /** A shell with a terminal, on this connection. */
    public interface Shell extends AutoCloseable {

        /** What the shell writes, including the escape sequences of the terminal. */
        InputStream output();

        /** What the shell reads, as if typed. */
        OutputStream input();

        OptionalInt exitCode();

        boolean isOpen();

        @Override
        void close();
    }

    public Shell openShell(int columns, int rows) throws IOException {
        ChannelShell channel = lease.connection().session().createShellChannel();
        try {
            channel.setAgentForwarding(false);
            channel.setPtyType("xterm-256color");
            channel.setPtyColumns(columns);
            channel.setPtyLines(rows);
            channel.setRedirectErrorStream(true);
            channel.open().verify(SshHop.ANSWER_TIMEOUT);
        } catch (IOException | RuntimeException e) {
            channel.close(true);
            throw e;
        }
        var input = channel.getInvertedIn();
        return new Shell() {
            @Override
            public InputStream output() {
                return channel.getInvertedOut();
            }

            @Override
            public OutputStream input() {
                return input;
            }

            @Override
            public OptionalInt exitCode() {
                var status = channel.getExitStatus();
                return status == null ? OptionalInt.empty() : OptionalInt.of(status);
            }

            @Override
            public boolean isOpen() {
                return channel.isOpen();
            }

            @Override
            public void close() {
                channel.close(false);
            }
        };
    }

    /** The files of the host, as its saved settings say to reach them. */
    public FileSource files() {
        FileAccess access = setup.files();
        return new FileSource() {
            @Override
            public RemoteFiles open() throws IOException {
                return access.open(lease.connection().session());
            }

            @Override
            public ServerShell openShell() throws IOException {
                return access.openShell(lease.connection().session());
            }

            @Override
            public String url() {
                return setup.fileUrl();
            }
        };
    }

    /** Does not wait. The connection stays open while terminals use it. */
    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            lease.release();
        }
    }

    /** Keeps the first bytes, and counts the others. */
    private static final class LimitedOutput extends OutputStream {

        private final java.io.ByteArrayOutputStream kept = new java.io.ByteArrayOutputStream();
        private final int limit;
        private boolean truncated;

        private LimitedOutput(int limit) {
            this.limit = limit;
        }

        @Override
        public synchronized void write(int value) {
            write(new byte[] {(byte) value}, 0, 1);
        }

        @Override
        public synchronized void write(byte[] bytes, int offset, int length) {
            int room = Math.max(0, limit - kept.size());
            if (length > room) {
                truncated = true;
            }
            kept.write(bytes, offset, Math.min(room, length));
        }

        private synchronized String text() {
            return kept.toString(UTF_8);
        }

        private synchronized boolean truncated() {
            return truncated;
        }
    }
}
