package app.tessilla.terminal;

import app.tessilla.vault.Secret;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(10)
class SudoPasswordOfferTest {

    private static final String HINT = "Premi Invio";
    private static final String CLEAR = "\0338\033[K";

    private final Server server = new Server();
    private final ByteArrayOutputStream sent = new ByteArrayOutputStream();
    private SudoPasswordOffer offer;
    private InputStream screen;

    @BeforeEach
    void open() {
        offer = new SudoPasswordOffer(server, sent, new SudoPassword("anna", new Secret("pàss word")), HINT);
        screen = offer.output();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "[sudo] password for anna: ",
            "[sudo] password di anna:",
            "[sudo] Mot de passe de anna : ",
            "[sudo] anna 的密码：",
            "[sudo: authenticate] Password: ",
            "\033[1m[sudo] password for anna:\033[0m "})
    void typesThePasswordWhenEnterFollowsThePrompt(String prompt) throws Exception {
        server.send("anna@web:~$ sudo ls\r\n" + prompt);
        assertEquals("anna@web:~$ sudo ls\r\n" + prompt, read());
        var hint = read();
        assertTrue(hint.startsWith("\0337") && hint.contains(" Tessilla ") && hint.contains(HINT), hint);

        type("\r");
        assertEquals(CLEAR, read());
        assertEquals("pàss word\n", sent());
        server.send("\r\nfile\r\n");
        assertEquals("\r\nfile\r\n", read());
    }

    /** Ubuntu 26.04 adds the markers of systemd before each command, on the line of the prompt. */
    @Test
    void ignoresTitlesAndMarkersOnTheLineOfThePrompt() throws Exception {
        var marker = "\033]3008;start=9a56;type=command;user=anna;hostname=web;cwd=/home/anna\033\\";
        server.send("sudo -v\r\n\033[?2004l\r" + marker);
        server.send("\033]0;sudo\007[sudo: authenticate] Password: ");
        read();
        read();
        assertTrue(read().contains(HINT));
        type("\r");
        assertEquals(CLEAR, read());
        assertEquals("pàss word\n", sent());
    }

    @Test
    void findsAPromptSplitAcrossReads() throws Exception {
        server.send("[su");
        server.send("do] password ");
        server.send("for anna: ");
        assertEquals("[su", read());
        assertEquals("do] password ", read());
        assertEquals("for anna: ", read());
        assertTrue(read().contains(HINT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[sudo] password for root: ", "[sudo] password for annabella: ", "Password: ",
            "echo '[sudo] password for anna: ' ; ls\r\n", "[sudo] password for anna: and more"})
    void offersNothingForOtherPrompts(String text) throws Exception {
        server.send(text);
        server.send("$ ");
        assertEquals(text, read());
        assertEquals("$ ", read());
        type("\r");
        assertEquals("\r", sent());
    }

    @Test
    void otherKeysAndNewLinesRemoveTheHint() throws Exception {
        server.send("[sudo] password for anna: ");
        read();
        read();
        // The screen reports the focus by itself: that does not count.
        type("\033[I");
        type("s");
        assertEquals(CLEAR, read());
        type("\r");
        assertEquals("\033[Is\r", sent());

        server.send("Sorry, try again.\r\n[sudo] password for anna: ");
        read();
        assertTrue(read().contains(HINT));
        server.send("\r\nsudo: timed out reading password\r\n");
        assertEquals(CLEAR, read());
        assertEquals("\r\nsudo: timed out reading password\r\n", read());
        type("\r");
        assertEquals("\033[Is\r\r", sent());
    }

    @Test
    void aRefusedPasswordIsNotOfferedAgain() throws Exception {
        server.send("[sudo] password for anna: ");
        read();
        read();
        type("\r");
        assertEquals(CLEAR, read());
        server.send("\r\nSorry, try again.\r\n[sudo] password for anna: ");
        assertEquals("\r\nSorry, try again.\r\n[sudo] password for anna: ", read());
        type("altra\r");
        server.send("\r\n$ sudo ls\r\n[sudo] password for anna: ");
        server.send("$ ");
        assertEquals("\r\n$ sudo ls\r\n[sudo] password for anna: ", read());
        assertEquals("$ ", read());
        assertEquals("pàss word\naltra\r", sent());
    }

    @Test
    void endsWithTheSession() throws Exception {
        server.send("bye\r\n");
        server.end();
        assertEquals("bye\r\n", read());
        assertEquals(-1, screen.read(new byte[10]));
    }

    @Test
    void doesNotKeepVeryLongLines() throws Exception {
        var line = "x".repeat(SudoPasswordOffer.MAX_LINE_BYTES);
        server.send(line);
        server.send("[sudo] password for anna: ");
        assertEquals(line, read());
        assertEquals("[sudo] password for anna: ", read());
        server.send("\r\n[sudo] password for anna: ");
        assertEquals("\r\n[sudo] password for anna: ", read());
        assertTrue(read().contains(HINT));
        assertFalse(sent().contains("pàss"));
    }

    private String read() throws IOException {
        var buffer = new byte[64 * 1024];
        int count = screen.read(buffer);
        return new String(buffer, 0, count, StandardCharsets.UTF_8);
    }

    private void type(String text) throws IOException {
        offer.input().write(text.getBytes(StandardCharsets.UTF_8));
    }

    private String sent() {
        synchronized (sent) {
            return sent.toString(StandardCharsets.UTF_8);
        }
    }

    /** The output of a session: each send arrives as one read. */
    private static final class Server extends InputStream {

        private static final byte[] END = new byte[0];
        private final LinkedBlockingQueue<byte[]> chunks = new LinkedBlockingQueue<>();

        void send(String text) {
            chunks.add(text.getBytes(StandardCharsets.UTF_8));
        }

        void end() {
            chunks.add(END);
        }

        @Override
        public int read() {
            throw new UnsupportedOperationException();
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            byte[] chunk;
            try {
                chunk = chunks.poll(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new java.io.InterruptedIOException();
            }
            if (chunk == null || chunk == END) {
                return -1;
            }
            System.arraycopy(chunk, 0, buffer, offset, chunk.length);
            return chunk.length;
        }
    }
}
