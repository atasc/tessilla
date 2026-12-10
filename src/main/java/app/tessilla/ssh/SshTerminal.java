package app.tessilla.ssh;

import app.tessilla.files.FileSource;
import app.tessilla.files.RemoteFiles;
import app.tessilla.files.FileAccess;
import app.tessilla.files.ServerShell;
import app.tessilla.terminal.EndAwareStream;
import app.tessilla.terminal.SudoPasswordOffer;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.terminal.UserPrompts;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.channel.ClientChannelEvent;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicBoolean;

import static app.tessilla.i18n.Texts.tr;

/** A shell on a remote host. */
public final class SshTerminal implements TerminalSession {

    /** Longest time that a closed terminal keeps its connection, to remove incomplete files. */
    private static final Duration HOLD_LIMIT = Duration.ofSeconds(5);

    private final ConnectionPool.Lease lease;
    private final FileAccess fileAccess;
    private final String fileId;
    private final String fileUrl;
    private final ChannelShell channel;
    private final OutputStream input;
    private final InputStream output;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Holds holds = new Holds();

    private SshTerminal(ConnectionPool.Lease lease, SshSetup setup, ChannelShell channel) {
        this.lease = lease;
        this.fileAccess = setup.files();
        this.fileId = setup.fileId();
        this.fileUrl = setup.fileUrl();
        this.channel = channel;
        OutputStream in = new FlushingStream(channel.getInvertedIn());
        // The server may send the exit code after the end of the output.
        InputStream out = new EndAwareStream(channel.getInvertedOut(), () -> channel.waitFor(
                EnumSet.of(ClientChannelEvent.EXIT_STATUS, ClientChannelEvent.CLOSED),
                EndAwareStream.MAX_WAIT_MILLIS));
        if (setup.sudoPassword().isPresent()) {
            var offer = new SudoPasswordOffer(out, in, setup.sudoPassword().get(), tr("sshTerminal.sudoPassword"));
            out = offer.output();
            in = offer.input();
        }
        this.input = in;
        this.output = out;
    }

    /** Describes the connection for each new terminal, so that changed credentials are used at once. */
    @FunctionalInterface
    public interface ConnectionSource {

        /** Called on a background thread. It may ask the user, and may be interrupted. */
        ConnectionSpec resolve(UserPrompts prompts) throws IOException;
    }

    /** Like {@link ConnectionSource}, for hosts with more settings. */
    @FunctionalInterface
    public interface SetupSource {

        /** Called on a background thread. It may ask the user, and may be interrupted. */
        SshSetup resolve(UserPrompts prompts) throws IOException;
    }

    /** Creates a factory whose sessions share their connection, if its description allows it. */
    public static Factory factory(ConnectionSource source, SshEnvironment environment, String title, String key) {
        return configured(prompts -> SshSetup.of(source.resolve(prompts)), environment, title, key);
    }

    /** Like {@link #factory}, for hosts with more settings. */
    public static Factory configured(SetupSource source, SshEnvironment environment, String title, String key) {
        return new Factory() {
            @Override
            public TerminalSession open(int columns, int rows, UserPrompts prompts) throws IOException {
                return SshTerminal.open(source.resolve(prompts), environment, prompts, columns, rows);
            }

            @Override
            public String title() {
                return title;
            }

            @Override
            public String key() {
                return key;
            }

            @Override
            public String restartLabel() {
                return tr("sshTerminal.reconnect");
            }

            @Override
            public boolean reconnects() {
                return true;
            }
        };
    }

    static SshTerminal open(ConnectionSpec spec, SshEnvironment environment, UserPrompts prompts,
                            int columns, int rows) throws IOException {
        return open(SshSetup.of(spec), environment, prompts, columns, rows);
    }

    private static SshTerminal open(SshSetup setup, SshEnvironment environment, UserPrompts prompts,
                                    int columns, int rows) throws IOException {
        var terminal = connect(setup, environment, prompts, columns, rows);
        if (!setup.startCommand().isEmpty()) {
            try {
                // As if the user had typed it: the shell reads it when it is ready.
                terminal.input.write((setup.startCommand() + "\r").getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                terminal.close();
                throw new SshFailure(tr("sshTerminal.commandNotSent", e.getMessage()), e);
            }
        }
        return terminal;
    }

    private static SshTerminal connect(SshSetup setup, SshEnvironment environment, UserPrompts prompts,
                                       int columns, int rows) throws IOException {
        var spec = setup.connection();
        while (true) {
            var lease = environment.connections().acquire(spec, environment, prompts);
            try {
                return new SshTerminal(lease, setup, openShell(lease.connection(), columns, rows));
            } catch (InterruptedIOException _) {
                lease.release();
                throw new SshCancelled();
            } catch (IOException | RuntimeException e) {
                if (!lease.reused()) {
                    lease.release();
                    throw new SshFailure(tr("sshTerminal.noShell", e.getMessage()), e);
                }
                // Servers limit the shells of a connection, and this one may also have just been lost.
                // Either way, another connection can work. A new one is never reused, so this ends.
                lease.release();
                lease.markFull();
            }
        }
    }

    private static ChannelShell openShell(SshConnection connection, int columns, int rows) throws IOException {
        var channel = connection.session().createShellChannel();
        try {
            channel.setAgentForwarding(false);
            channel.setPtyType("xterm-256color");
            channel.setPtyColumns(columns);
            channel.setPtyLines(rows);
            channel.setRedirectErrorStream(true);
            channel.open().verify(SshHop.ANSWER_TIMEOUT);
            return channel;
        } catch (IOException | RuntimeException e) {
            channel.close(false);
            throw e;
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

    /** Uses this connection, so there is no second login. */
    @Override
    public Optional<FileSource> files() {
        return Optional.of(new FileSource() {
            @Override
            public RemoteFiles open() throws IOException {
                return fileAccess.open(lease.connection().session());
            }

            @Override
            public ServerShell openShell() throws IOException {
                return fileAccess.openShell(lease.connection().session());
            }

            @Override
            public String url() {
                return fileUrl;
            }

            @Override
            public Hold hold() throws IOException {
                return holds.add();
            }

            @Override
            public String id() {
                return fileId;
            }
        });
    }

    @Override
    public Optional<PortForwards> forwards() {
        return Optional.of(lease.connection().forwards());
    }

    @Override
    public InputStream output() {
        return output;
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
            // Other terminals may be using the connection, so the server must be told to end this shell.
            // An immediate close would not tell it. This one does not wait for the answer.
            channel.close(false);
            if (holds.endIfNone()) {
                lease.release();
            } else {
                // Not a daemon, so Tessilla waits for it before it ends.
                Thread.ofPlatform().daemon(false).name("ssh-finish").start(() -> {
                    holds.awaitEnd(HOLD_LIMIT);
                    lease.release();
                });
            }
        }
    }

    /** Counts what still needs the connection. Nothing can be added after the end. */
    private static final class Holds {

        private int count;
        private boolean ended;

        private synchronized FileSource.Hold add() throws IOException {
            if (ended) {
                throw new IOException(tr("sshTerminal.closed"));
            }
            count++;
            var released = new AtomicBoolean();
            return () -> {
                if (released.compareAndSet(false, true)) {
                    remove();
                }
            };
        }

        private synchronized void remove() {
            count--;
            notifyAll();
        }

        private synchronized boolean endIfNone() {
            ended = count == 0;
            return ended;
        }

        /** Waits for everything to finish, but not longer than the limit. */
        private synchronized void awaitEnd(Duration limit) {
            long deadline = System.nanoTime() + limit.toNanos();
            try {
                for (long left = limit.toMillis(); count > 0 && left > 0;
                     left = (deadline - System.nanoTime()) / 1_000_000) {
                    wait(left);
                }
            } catch (InterruptedException _) {
                // Nobody does this. Closing the connection now is still right.
            }
            ended = true;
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
