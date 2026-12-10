package app.tessilla.terminal;

import app.tessilla.storage.UserDirectories;
import com.pty4j.PtyProcess;
import com.pty4j.PtyProcessBuilder;
import com.pty4j.WinSize;
import com.pty4j.unix.UnixPtyProcess;
import io.github.vlaaad.ghosttyfx.TerminalSize;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** A process running on a local pseudo-terminal. */
public final class LocalTerminal implements TerminalSession {

    private static final long HANGUP_GRACE_MILLIS = 1_000;

    private static final LazyConstant<List<String>> DEFAULT_SHELL = LazyConstant.of(() -> {
        var shell = System.getenv("SHELL");
        if ((shell == null || shell.isBlank()) && System.getProperty("os.name", "").startsWith("Windows")) {
            // Windows has no SHELL; pty4j runs the console programs through ConPTY.
            return List.of("powershell.exe", "-NoLogo");
        }
        var program = shell == null || shell.isBlank() ? "/bin/sh" : shell;
        // On macOS terminals start a login shell: an app opened from the Finder gets only a short PATH,
        // which the login files (path_helper in /etc/zprofile) complete.
        return System.getProperty("os.name", "").startsWith("Mac") ? List.of(program, "-l") : List.of(program);
    });

    private final PtyProcess process;
    private final InputStream output;
    private final AtomicBoolean closed = new AtomicBoolean();

    private LocalTerminal(PtyProcess process) {
        this.process = process;
        this.output = new EndAwareStream(process.getInputStream(),
                () -> process.waitFor(EndAwareStream.MAX_WAIT_MILLIS, TimeUnit.MILLISECONDS));
    }

    public static LocalTerminal openShell(int columns, int rows) throws IOException {
        return open(DEFAULT_SHELL.get(), columns, rows);
    }

    public static LocalTerminal open(List<String> command, int columns, int rows) throws IOException {
        var environment = new HashMap<>(System.getenv());
        environment.put("TERM", "xterm-256color");
        environment.put("COLORTERM", "truecolor");
        var process = new PtyProcessBuilder(command.toArray(String[]::new))
                .setEnvironment(environment)
                .setDirectory(UserDirectories.home().toString())
                .setInitialColumns(columns)
                .setInitialRows(rows)
                .start();
        return new LocalTerminal(process);
    }

    /** Completes with the exit code when the command ends. */
    public java.util.concurrent.CompletableFuture<Integer> ended() {
        return process.onExit().thenApply(Process::exitValue);
    }

    /** Process ID of the command attached to this terminal. */
    public long pid() {
        return process.pid();
    }

    /** Size currently set on the pseudo-terminal. */
    public TerminalSize size() {
        try {
            var size = process.getWinSize();
            return new TerminalSize(size.getColumns(), size.getRows());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public OptionalInt exitCode() {
        return process.isAlive() ? OptionalInt.empty() : OptionalInt.of(process.exitValue());
    }

    /** True when the shell has child processes, in the foreground or in the background. */
    @Override
    public boolean busy() {
        return process.isAlive()
                && ProcessHandle.of(process.pid()).map(shell -> shell.children().findAny().isPresent()).orElse(false);
    }

    @Override
    public InputStream output() {
        return output;
    }

    @Override
    public OutputStream input() {
        return process.getOutputStream();
    }

    @Override
    public void resize(int columns, int rows, int widthPx, int heightPx) {
        process.setWinSize(new WinSize(columns, rows));
    }

    /**
     * Hangs up like a terminal emulator does: interactive shells ignore SIGTERM but act on SIGHUP.
     * Returns immediately. The reaper is not a daemon, so the JVM waits for it before exiting.
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true) || !process.isAlive()) {
            return;
        }
        if (process instanceof UnixPtyProcess unix) {
            unix.hangup();
        } else {
            process.destroy();
        }
        Thread.ofPlatform().daemon(false).name("terminal-reaper-" + process.pid()).start(() -> {
            try {
                if (!process.waitFor(HANGUP_GRACE_MILLIS, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                }
            } catch (InterruptedException _) {
                process.destroyForcibly();
            }
        });
    }
}
