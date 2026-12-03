package app.tessera.terminal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.regex.Pattern;

/**
 * Offers to type a saved password when sudo asks for it. It sits between a session and the screen:
 * when the last line of the output is the sudo prompt of the user, a hint appears after it, and Enter
 * types the password. Any other key, or more output on a new line, removes the hint. If sudo asks again
 * right after the password was typed, the password is wrong, and it is no longer offered in this terminal.
 */
public final class SudoPasswordOffer {

    /** A longer line is not a prompt, and is not kept. */
    static final int MAX_LINE_BYTES = 4096;
    private static final String MARKER = "[sudo";
    /**
     * Control sequences, which do not appear on the screen as text: strings such as titles, or the OSC 3008
     * markers that systemd adds before each command, then colors and cursor moves, then single characters.
     */
    private static final Pattern CONTROLS = Pattern.compile(
            "\u001b[\\]PX^_][^\u0007\u001b]*(?:\u0007|\u001b\\\\)?"
                    + "|\u001b\\[[0-?]*[ -/]*[@-~]|\u001b[ -/]*[0-~]|[\u0000-\u001f]");
    /**
     * The prompt of sudo in every language, such as {@code [sudo] password for anna:}, and the one of
     * sudo-rs, {@code [sudo: authenticate] Password:}, which does not name the user.
     */
    private static final Pattern PROMPT = Pattern.compile("\\[sudo(?<rs>: authenticate)?] (?<text>.*?)\\s*[:：]\\s*");
    /** Goes back to where the hint started, saved before it, and removes it. */
    private static final byte[] CLEAR = "\0338\033[K".getBytes(StandardCharsets.US_ASCII);
    /** Sent by the screen when it gains or loses the focus, if the program asked for it: nobody typed them. */
    private static final List<byte[]> FOCUS = List.of(
            "\033[I".getBytes(StandardCharsets.US_ASCII), "\033[O".getBytes(StandardCharsets.US_ASCII));

    private sealed interface Item {
    }

    private record Data(byte[] bytes) implements Item {
    }

    private record Failure(IOException problem) implements Item {
    }

    private enum End implements Item { INSTANCE }

    private final InputStream source;
    private final OutputStream target;
    private final SudoPassword password;
    private final byte[] hint;
    private final LinkedBlockingQueue<Item> items = new LinkedBlockingQueue<>();
    private final Output output = new Output();
    private final Input input = new Input();

    /** The current line of the output. Only the thread that copies the output uses it. */
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private boolean lineTooLong;

    private final Object lock = new Object();
    /** Whether the hint is on the screen, and Enter types the password. */
    private boolean offered;
    /** Whether the password was the last thing typed. */
    private boolean typed;
    /** Whether sudo refused the password. */
    private boolean refused;

    /**
     * @param source   output of the session
     * @param target   input of the session
     * @param hintText what the hint says, such as "Press Enter to type the saved password"
     */
    public SudoPasswordOffer(InputStream source, OutputStream target, SudoPassword password, String hintText) {
        this.source = source;
        this.target = target;
        this.password = password;
        this.hint = ("\0337\033[0;30;47m Tessera \033[0m \033[90m" + hintText + "\033[0m")
                .getBytes(StandardCharsets.UTF_8);
    }

    /** The output for the screen, with the hint. Read it from one thread only. */
    public InputStream output() {
        return output;
    }

    /** The input of the session, where Enter can type the password. */
    public OutputStream input() {
        return input;
    }

    private void copy() {
        var buffer = new byte[16 * 1024];
        try {
            while (true) {
                int count = source.read(buffer);
                if (count < 0) {
                    break;
                }
                if (count > 0) {
                    received(Arrays.copyOf(buffer, count));
                }
            }
            items.add(End.INSTANCE);
        } catch (InterruptedIOException _) {
            items.add(End.INSTANCE);
        } catch (IOException e) {
            items.add(new Failure(e));
        }
    }

    private void received(byte[] bytes) {
        boolean prompt = isPromptAfter(bytes);
        synchronized (lock) {
            if (offered && lastLineBreak(bytes) >= 0) {
                // Sudo gave up waiting, or the program went on: Enter must not type the password.
                offered = false;
                items.add(new Data(CLEAR));
            }
            items.add(new Data(bytes));
            if (prompt) {
                if (typed) {
                    refused = true;
                }
                typed = false;
                if (!refused && !offered) {
                    offered = true;
                    items.add(new Data(hint));
                }
            }
        }
    }

    /** Whether the line shown after these bytes is a sudo prompt for the user. */
    private boolean isPromptAfter(byte[] bytes) {
        int lineBreak = lastLineBreak(bytes);
        if (lineBreak >= 0) {
            line.reset();
            lineTooLong = false;
        }
        int tail = bytes.length - lineBreak - 1;
        if (lineTooLong || line.size() + tail > MAX_LINE_BYTES) {
            line.reset();
            lineTooLong = true;
            return false;
        }
        line.write(bytes, lineBreak + 1, tail);
        var text = line.toString(StandardCharsets.UTF_8);
        if (tail == 0 || !text.contains(MARKER)) {
            return false;
        }
        var match = PROMPT.matcher(CONTROLS.matcher(text).replaceAll(""));
        if (!match.matches()) {
            return false;
        }
        line.reset();
        // Sudo asks for the password of the user who runs it, unless it is configured otherwise.
        return match.group("rs") != null
                || Arrays.asList(match.group("text").split("\\s+")).contains(password.user());
    }

    private static int lastLineBreak(byte[] bytes) {
        for (int index = bytes.length - 1; index >= 0; index--) {
            if (bytes[index] == '\n' || bytes[index] == '\r') {
                return index;
            }
        }
        return -1;
    }

    private final class Output extends InputStream {

        private boolean started;
        private byte[] current = new byte[0];
        private int position;
        private boolean ended;
        private IOException failure;

        @Override
        public int read() throws IOException {
            var one = new byte[1];
            int count = read(one, 0, 1);
            return count < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            if (!started) {
                started = true;
                Thread.ofPlatform().daemon().name("tessera-sudo-password").start(SudoPasswordOffer.this::copy);
            }
            while (position >= current.length) {
                if (failure != null) {
                    throw failure;
                }
                if (ended) {
                    return -1;
                }
                take();
            }
            int count = Math.min(length, current.length - position);
            System.arraycopy(current, position, buffer, offset, count);
            position += count;
            return count;
        }

        @Override
        public int available() {
            return current.length - position;
        }

        @Override
        public void close() throws IOException {
            ended = true;
            source.close();
        }

        private void take() throws IOException {
            Item item;
            try {
                item = items.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Closed");
            }
            switch (item) {
                case Data(var bytes) -> {
                    current = bytes;
                    position = 0;
                }
                case Failure(var problem) -> failure = problem;
                case End _ -> ended = true;
            }
        }
    }

    private final class Input extends OutputStream {

        @Override
        public void write(int value) throws IOException {
            write(new byte[]{(byte) value}, 0, 1);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            var typedBytes = Arrays.copyOfRange(bytes, offset, offset + length);
            boolean typePassword = false;
            if (FOCUS.stream().noneMatch(focus -> Arrays.equals(focus, typedBytes))) {
                synchronized (lock) {
                    if (offered) {
                        offered = false;
                        items.add(new Data(CLEAR));
                        typePassword = length == 1 && (typedBytes[0] == '\r' || typedBytes[0] == '\n');
                    }
                    typed = typePassword;
                }
            }
            // Outside the lock: the session may wait for its output to be read before it takes more input.
            if (typePassword) {
                target.write((password.password().reveal() + "\n").getBytes(StandardCharsets.UTF_8));
            } else {
                target.write(bytes, offset, length);
            }
        }

        @Override
        public void flush() throws IOException {
            target.flush();
        }

        @Override
        public void close() throws IOException {
            target.close();
        }
    }
}
