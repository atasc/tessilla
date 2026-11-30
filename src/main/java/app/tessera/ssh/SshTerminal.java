package app.tessera.ssh;

import app.tessera.terminal.TerminalSession;
import app.tessera.terminal.UserPrompts;
import org.apache.sshd.client.channel.ChannelShell;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicBoolean;

/** A shell on a remote host. */
public final class SshTerminal implements TerminalSession {

    private final SshConnection connection;
    private final ChannelShell channel;
    private final OutputStream input;
    private final AtomicBoolean closed = new AtomicBoolean();

    private SshTerminal(SshConnection connection, ChannelShell channel) {
        this.connection = connection;
        this.channel = channel;
        this.input = new FlushingStream(channel.getInvertedIn());
    }

    /** Creates a factory whose sessions each use their own connection. */
    public static Factory factory(SshRoute route, SshEnvironment environment, String title) {
        return new Factory() {
            @Override
            public TerminalSession open(int columns, int rows, UserPrompts prompts) throws IOException {
                return SshTerminal.open(route, environment, prompts, columns, rows);
            }

            @Override
            public String title() {
                return title;
            }

            @Override
            public String restartLabel() {
                return "Riconnetti";
            }
        };
    }

    static SshTerminal open(SshRoute route, SshEnvironment environment, UserPrompts prompts, int columns, int rows)
            throws IOException {
        var connection = SshConnection.open(route, environment, prompts);
        try {
            var channel = connection.session().createShellChannel();
            channel.setAgentForwarding(false);
            channel.setPtyType("xterm-256color");
            channel.setPtyColumns(columns);
            channel.setPtyLines(rows);
            channel.setRedirectErrorStream(true);
            channel.open().verify(SshHop.CONNECT_TIMEOUT);
            return new SshTerminal(connection, channel);
        } catch (IOException | RuntimeException e) {
            connection.close();
            throw new SshFailure("Il server non ha aperto una shell: " + e.getMessage(), e);
        }
    }

    @Override
    public OptionalInt exitCode() {
        var status = channel.getExitStatus();
        return status == null ? OptionalInt.empty() : OptionalInt.of(status);
    }

    /** What runs on the server is not known, so an open connection always counts as busy. */
    @Override
    public boolean busy() {
        return !closed.get() && channel.isOpen();
    }

    @Override
    public InputStream output() {
        return channel.getInvertedOut();
    }

    @Override
    public OutputStream input() {
        return input;
    }

    @Override
    public void resize(int columns, int rows, int widthPx, int heightPx) throws IOException {
        channel.sendWindowChange(columns, rows);
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            Thread.ofPlatform().name("ssh-close").start(connection::close);
        }
    }

    /** Sends every write at once: the SSH channel buffers its input, and GhosttyFX never flushes it. */
    private static final class FlushingStream extends FilterOutputStream {

        private FlushingStream(OutputStream target) {
            super(target);
        }

        @Override
        public void write(int value) throws IOException {
            out.write(value);
            out.flush();
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            out.write(bytes, offset, length);
            out.flush();
        }
    }
}
