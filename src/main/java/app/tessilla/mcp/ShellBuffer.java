package app.tessilla.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * An interactive shell for an assistant: collects what the shell writes until it is read, and sends
 * what the assistant types. The output keeps only its last part, if nobody reads it.
 */
final class ShellBuffer implements AutoCloseable {

    static final int MAX_KEPT_CHARS = 512 * 1024;
    /** After some output, this much silence means that the program is probably waiting. */
    private static final long QUIET_MILLIS = 400;

    /** Sequences of the terminal: CSI, OSC, DCS and the like, and two-character escapes. */
    private static final Pattern ESCAPES = Pattern.compile(
            "\u001B\\[[0-?]*[ -/]*[@-~]"
                    + "|\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)"
                    + "|\u001B[PX^_][^\u001B]*\u001B\\\\"
                    + "|\u001B[()*+][0-9A-Za-z]"
                    + "|\u001B[@-Z\\\\-_=>78]");
    private static final Pattern CONTROLS = Pattern.compile("[\\x00-\\x08\\x0B-\\x1F\\x7F]");

    private final OutputStream input;
    private final AutoCloseable owner;
    private final BooleanSupplier open;
    private final StringBuilder unread = new StringBuilder();
    private boolean dropped;
    private boolean ended;
    private long lastOutput;

    /**
     * @param owner closed with this buffer
     * @param open  whether the shell still runs
     */
    ShellBuffer(InputStream output, OutputStream input, AutoCloseable owner, BooleanSupplier open) {
        this.input = input;
        this.owner = owner;
        this.open = open;
        Thread.ofVirtual().name("mcp-shell").start(() -> pump(output));
    }

    private void pump(InputStream output) {
        var buffer = new char[8192];
        try (var reader = new InputStreamReader(output, UTF_8)) {
            for (int read; (read = reader.read(buffer)) >= 0; ) {
                append(buffer, read);
            }
        } catch (IOException _) {
            // The shell was closed.
        } finally {
            synchronized (this) {
                ended = true;
                notifyAll();
            }
        }
    }

    private synchronized void append(char[] chars, int length) {
        unread.append(chars, 0, length);
        if (unread.length() > MAX_KEPT_CHARS) {
            unread.delete(0, unread.length() - MAX_KEPT_CHARS);
            dropped = true;
        }
        lastOutput = System.nanoTime();
        notifyAll();
    }

    void send(String text) throws IOException {
        input.write(text.getBytes(UTF_8));
        input.flush();
    }

    /**
     * Waits for output, then returns what was not read yet. It returns earlier when the output stops
     * for a moment after something arrived, or when the shell ends.
     *
     * @param raw whether to keep the escape sequences of the terminal
     */
    synchronized String read(Duration wait, boolean raw) throws InterruptedException {
        long deadline = System.nanoTime() + wait.toNanos();
        while (!ended) {
            long now = System.nanoTime();
            if (now >= deadline) {
                break;
            }
            long quietEnd = lastOutput + QUIET_MILLIS * 1_000_000;
            if (!unread.isEmpty() && now >= quietEnd) {
                break;
            }
            long until = unread.isEmpty() ? deadline : Math.min(deadline, quietEnd);
            long millis = Math.max(1, (until - now) / 1_000_000);
            wait(millis);
        }
        var text = unread.toString();
        unread.setLength(0);
        var result = new StringBuilder();
        if (dropped) {
            result.append("[earlier output was dropped]\n");
            dropped = false;
        }
        result.append(raw ? text : clean(text));
        if (ended || !open.getAsBoolean()) {
            result.append("\n[the shell has ended]");
        }
        return result.toString();
    }

    synchronized boolean ended() {
        return ended || !open.getAsBoolean();
    }

    /** Makes the output of a terminal readable as plain text. */
    static String clean(String text) {
        var plain = ESCAPES.matcher(text).replaceAll("");
        plain = plain.replace("\r\n", "\n");
        // A carriage return alone rewrites the line, like a progress bar: only the last version counts.
        var lines = new StringBuilder();
        for (var line : plain.split("\n", -1)) {
            int carriage = line.lastIndexOf('\r', line.length() - 2);
            var last = carriage >= 0 ? line.substring(carriage + 1) : line;
            if (!lines.isEmpty()) {
                lines.append('\n');
            }
            lines.append(applyBackspaces(last.replace("\r", "")));
        }
        return CONTROLS.matcher(lines).replaceAll("");
    }

    private static String applyBackspaces(String line) {
        if (line.indexOf('\b') < 0) {
            return line;
        }
        var result = new StringBuilder();
        for (char c : line.toCharArray()) {
            if (c == '\b') {
                if (!result.isEmpty()) {
                    result.setLength(result.length() - 1);
                }
            } else {
                result.append(c);
            }
        }
        return result.toString();
    }

    @Override
    public void close() {
        try {
            owner.close();
        } catch (Exception _) {
            // It is being abandoned in any case.
        }
    }
}
