package app.tessera.terminal;

import io.github.vlaaad.ghosttyfx.Terminal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Base64;
import java.util.Queue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;

/**
 * The output of a program on its way to the screen, unchanged. Along the way:
 * <ul>
 *   <li>text that the program copies with OSC 52 goes to {@code onCopy}. Requests to read the
 *       clipboard get no answer: a program must never see what the user copied elsewhere;</li>
 *   <li>{@link #suspendMouse()} gives the mouse back to the screen, which can then select text and
 *       open links, without the program knowing. {@link #resumeMouse()} restores the mode that the
 *       program chose last.</li>
 * </ul>
 * The screen must read the output from one thread only.
 */
public final class ProgramOutput implements Terminal {

    /** Longer texts are not copied: a program cannot fill the memory. */
    static final int MAX_COPIED_BYTES = 1024 * 1024;
    private static final int ESC = 0x1b;
    private static final int BEL = 0x07;
    /** Modes that send the mouse to the program. Setting one replaces the others; resetting any stops it. */
    private static final int[] MOUSE_MODES = {9, 1000, 1002, 1003};

    private enum State { TEXT, ESCAPE, ESCAPE_INTERMEDIATE, CSI, OSC, OSC_ESCAPE, STRING, STRING_ESCAPE }

    private sealed interface Item {
    }

    private record Data(byte[] bytes, int length) implements Item {
    }

    private record Failure(IOException problem) implements Item {
    }

    private enum Signal implements Item { END, SUSPEND, RESUME }

    private final Terminal terminal;
    private final Consumer<String> onCopy;
    private final LinkedBlockingQueue<Item> items = new LinkedBlockingQueue<>();
    private final Stream stream = new Stream();
    private boolean started;

    /** @param onCopy receives the text copied by the program, on the thread that reads the output */
    public ProgramOutput(Terminal terminal, Consumer<String> onCopy) {
        this.terminal = terminal;
        this.onCopy = onCopy;
    }

    @Override
    public synchronized InputStream output() throws Exception {
        if (!started) {
            var source = terminal.output();
            Thread.ofPlatform().daemon().name("tessera-program-output").start(() -> copy(source));
            started = true;
        }
        return stream;
    }

    @Override
    public OutputStream input() throws Exception {
        return terminal.input();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void resize(int columns, int rows) throws Exception {
        terminal.resize(columns, rows);
    }

    @Override
    public void resize(int columns, int rows, int widthPx, int heightPx) throws Exception {
        terminal.resize(columns, rows, widthPx, heightPx);
    }

    /** Closing the terminal ends its output, and the thread that copies it, after the last bytes. */
    @Override
    public void close() throws Exception {
        terminal.close();
    }

    /** The screen handles the mouse until {@link #resumeMouse()}. */
    public void suspendMouse() {
        items.add(Signal.SUSPEND);
    }

    public void resumeMouse() {
        items.add(Signal.RESUME);
    }

    private void copy(InputStream source) {
        var buffer = new byte[16 * 1024];
        try {
            while (true) {
                int count = source.read(buffer);
                if (count < 0) {
                    break;
                }
                if (count > 0) {
                    items.add(new Data(buffer.clone(), count));
                }
            }
            items.add(Signal.END);
        } catch (InterruptedIOException _) {
            items.add(Signal.END);
        } catch (IOException e) {
            items.add(new Failure(e));
        }
    }

    /** Reads the items in order, and adds the changes of the mouse only between two sequences. */
    private final class Stream extends InputStream {

        private final Queue<byte[]> ready = new ArrayDeque<>();
        private final Queue<Signal> waiting = new ArrayDeque<>();
        private byte[] current = new byte[0];
        private int position;
        private boolean ended;
        private IOException failure;

        private State state = State.TEXT;
        private final StringBuilder parameters = new StringBuilder();
        private final ByteArrayOutputStream command = new ByteArrayOutputStream();
        private boolean commandTooLong;
        /** UTF-8 bytes still missing in the current character. */
        private int continuation;
        /** The mode that the program chose last, or 0 if it does not use the mouse. */
        private int mouseMode;
        private boolean suspended;

        @Override
        public int read() throws IOException {
            var one = new byte[1];
            int count = read(one, 0, 1);
            return count < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] target, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            while (position >= current.length) {
                if (!ready.isEmpty()) {
                    current = ready.remove();
                    position = 0;
                    continue;
                }
                if (failure != null) {
                    throw failure;
                }
                if (ended) {
                    return -1;
                }
                take();
            }
            int count = Math.min(length, current.length - position);
            System.arraycopy(current, position, target, offset, count);
            position += count;
            return count;
        }

        @Override
        public int available() {
            return current.length - position;
        }

        @Override
        public void close() {
            ended = true;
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
                case Data(var bytes, int length) -> scan(bytes, length);
                case Failure(var problem) -> failure = problem;
                case Signal.END -> ended = true;
                case Signal signal -> {
                    waiting.add(signal);
                    flushSignals();
                }
            }
        }

        /** Passes the bytes on. Signals that arrived during a sequence go right after it. */
        private void scan(byte[] bytes, int length) {
            int start = 0;
            for (int index = 0; index < length; index++) {
                accept(bytes[index] & 0xff);
                if (!waiting.isEmpty() && isBetweenSequences()) {
                    ready.add(Arrays.copyOfRange(bytes, start, index + 1));
                    start = index + 1;
                    flushSignals();
                }
            }
            if (start < length) {
                ready.add(Arrays.copyOfRange(bytes, start, length));
            }
        }

        private boolean isBetweenSequences() {
            return state == State.TEXT && continuation == 0;
        }

        private void flushSignals() {
            if (!isBetweenSequences()) {
                return;
            }
            while (!waiting.isEmpty()) {
                var signal = waiting.remove();
                if (signal == Signal.SUSPEND && !suspended && mouseMode != 0) {
                    suspended = true;
                    // Resetting one of the modes stops the mouse, whichever was set.
                    ready.add("\033[?1000l".getBytes(StandardCharsets.US_ASCII));
                } else if (signal == Signal.RESUME && suspended) {
                    suspended = false;
                    if (mouseMode != 0) {
                        ready.add(("\033[?" + mouseMode + "h").getBytes(StandardCharsets.US_ASCII));
                    }
                }
            }
        }

        private void accept(int value) {
            // These stop any sequence, as on a real terminal.
            if (value == 0x18 || value == 0x1a) {
                state = State.TEXT;
                continuation = 0;
                return;
            }
            switch (state) {
                case TEXT -> text(value);
                case ESCAPE -> escape(value);
                case ESCAPE_INTERMEDIATE -> {
                    if (value >= 0x30) {
                        state = State.TEXT;
                    }
                }
                case CSI -> {
                    if (value >= 0x40 && value <= 0x7e) {
                        csi(parameters.toString(), (char) value);
                        state = State.TEXT;
                    } else if (parameters.length() < 256) {
                        parameters.append((char) value);
                    }
                }
                case OSC -> {
                    if (value == BEL) {
                        osc();
                    } else if (value == ESC) {
                        state = State.OSC_ESCAPE;
                    } else {
                        collect(value);
                    }
                }
                case OSC_ESCAPE -> {
                    if (value == '\\') {
                        osc();
                    } else {
                        // Not a terminator: the sequence ends and a new one starts.
                        state = State.ESCAPE;
                        escape(value);
                    }
                }
                case STRING -> state = value == ESC ? State.STRING_ESCAPE : value == BEL ? State.TEXT : State.STRING;
                case STRING_ESCAPE -> state = value == '\\' ? State.TEXT : State.STRING;
            }
        }

        private void text(int value) {
            if (value == ESC) {
                state = State.ESCAPE;
                continuation = 0;
            } else if (continuation > 0 && (value & 0xc0) == 0x80) {
                continuation--;
            } else if ((value & 0xe0) == 0xc0) {
                continuation = 1;
            } else if ((value & 0xf0) == 0xe0) {
                continuation = 2;
            } else if ((value & 0xf8) == 0xf0) {
                continuation = 3;
            } else {
                continuation = 0;
            }
        }

        private void escape(int value) {
            switch (value) {
                case '[' -> {
                    parameters.setLength(0);
                    state = State.CSI;
                }
                case ']' -> {
                    command.reset();
                    commandTooLong = false;
                    state = State.OSC;
                }
                case 'P', 'X', '^', '_' -> state = State.STRING;
                case 'c' -> {
                    // A full reset also stops the mouse.
                    mouseMode = 0;
                    suspended = false;
                    state = State.TEXT;
                }
                case ESC -> state = State.ESCAPE;
                default -> state = value >= 0x20 && value <= 0x2f ? State.ESCAPE_INTERMEDIATE : State.TEXT;
            }
        }

        private void csi(String text, char last) {
            if ((last != 'h' && last != 'l') || !text.startsWith("?")) {
                return;
            }
            for (var part : text.substring(1).split(";")) {
                int mode;
                try {
                    mode = Integer.parseInt(part);
                } catch (NumberFormatException _) {
                    continue;
                }
                for (int known : MOUSE_MODES) {
                    if (mode == known) {
                        mouseMode = last == 'h' ? mode : 0;
                        // The program changed it: the screen follows the program again.
                        suspended = false;
                    }
                }
            }
        }

        private void collect(int value) {
            if (command.size() < MAX_COPIED_BYTES * 4 / 3 + 16) {
                command.write(value);
            } else {
                commandTooLong = true;
            }
        }

        private void osc() {
            state = State.TEXT;
            if (commandTooLong) {
                return;
            }
            var text = command.toString(StandardCharsets.ISO_8859_1);
            if (!text.startsWith("52;")) {
                return;
            }
            int separator = text.indexOf(';', 3);
            if (separator < 0) {
                return;
            }
            var data = text.substring(separator + 1);
            // "?" asks for the clipboard, and an empty text would empty it: neither is done.
            if (data.isEmpty() || data.equals("?")) {
                return;
            }
            try {
                // Some programs split long texts into lines.
                var bytes = Base64.getDecoder().decode(data.replaceAll("[\\r\\n ]", ""));
                if (bytes.length > 0 && bytes.length <= MAX_COPIED_BYTES) {
                    onCopy.accept(new String(bytes, StandardCharsets.UTF_8));
                }
            } catch (IllegalArgumentException _) {
                // Not base64: nothing is copied.
            }
        }
    }
}
