package app.tessera.terminal;

import io.github.vlaaad.ghosttyfx.Terminal;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** A terminal that shows a message after the end of its output. */
public final class FinalMessage implements Terminal {

    /**
     * A lost connection can leave a full-screen program on the screen. This goes back to the normal
     * screen, where saving the cursor first makes the restore harmless if it is already there.
     * Then it turns off the mouse, the colors and the line-drawing characters, and shows the cursor.
     */
    private static final String RESET = "\0337\033[?1049l\033[?1000;1002;1003l\033[0m\033(B\017\033[?25h";

    private final Terminal terminal;
    private final InputStream output;

    /** @param lines lines of the message, which can contain escape sequences */
    public FinalMessage(Terminal terminal, String... lines) throws Exception {
        this.terminal = terminal;
        var message = RESET + "\r\n" + String.join("\r\n", lines) + "\r\n";
        output = new MessageStream(terminal.output(), message.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public InputStream output() {
        return output;
    }

    @Override
    public OutputStream input() throws Exception {
        return terminal.input();
    }

    @Override
    public void resize(int columns, int rows) throws Exception {
        terminal.resize(columns, rows);
    }

    @Override
    public void resize(int columns, int rows, int widthPx, int heightPx) throws Exception {
        terminal.resize(columns, rows, widthPx, heightPx);
    }

    @Override
    public void close() throws Exception {
        terminal.close();
    }

    private static final class MessageStream extends FilterInputStream {

        private final InputStream message;
        private boolean ended;

        private MessageStream(InputStream source, byte[] message) {
            super(source);
            this.message = new ByteArrayInputStream(message);
        }

        @Override
        public int read() throws IOException {
            if (!ended) {
                int value = in.read();
                if (value >= 0) {
                    return value;
                }
                ended = true;
            }
            return message.read();
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (!ended) {
                int count = in.read(buffer, offset, length);
                if (count >= 0) {
                    return count;
                }
                ended = true;
            }
            return message.read(buffer, offset, length);
        }

        @Override
        public int available() throws IOException {
            return ended ? message.available() : in.available();
        }
    }
}
