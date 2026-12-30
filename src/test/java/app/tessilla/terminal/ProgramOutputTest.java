package app.tessilla.terminal;

import io.github.vlaaad.ghosttyfx.Terminal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ProgramOutputTest {

  private static final byte[] END = new byte[0];

  /**
   * Output that the test gives one piece at a time, as a program does.
   */
  private final LinkedBlockingQueue<Object> pieces = new LinkedBlockingQueue<>();
  private final List<String> copied = new ArrayList<>();
  /**
   * What reaches the program.
   */
  private final ByteArrayOutputStream typed = new ByteArrayOutputStream();
  private final ProgramOutput output = new ProgramOutput(new Terminal() {
    @Override
    public InputStream output() {
      return new InputStream() {
        private byte[] current = new byte[0];
        private int position;

        @Override
        public int read() throws IOException {
          var one = new byte[1];
          return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] target, int offset, int length) throws IOException {
          while (position >= current.length) {
            Object next;
            try {
              next = pieces.take();
            } catch (InterruptedException e) {
              throw new IOException(e);
            }
            if (next instanceof IOException problem) {
              throw problem;
            }
            if (next == END) {
              return -1;
            }
            current = (byte[]) next;
            position = 0;
          }
          int count = Math.min(length, current.length - position);
          System.arraycopy(current, position, target, offset, count);
          position += count;
          return count;
        }
      };
    }

    @Override
    public OutputStream input() {
      return typed;
    }

    @Override
    public void close() {
      pieces.add(END);
    }
  }, copied::add);

  private void send(String text) {
    pieces.add(text.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * Reads exactly this text, waiting for it.
   */
  private void expect(InputStream stream, String text) throws IOException {
    var wanted = text.getBytes(StandardCharsets.UTF_8);
    var received = new ByteArrayOutputStream();
    var buffer = new byte[wanted.length];
    while (received.size() < wanted.length) {
      int count = stream.read(buffer, 0, wanted.length - received.size());
      if (count < 0) {
        break;
      }
      received.write(buffer, 0, count);
    }
    assertEquals(text, received.toString(StandardCharsets.UTF_8));
  }

  private static String osc52(String target, String text) {
    return "\033]52;" + target + ";" + Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void passesEveryByteOnUnchanged() throws Exception {
    var stream = output.output();
    var all = new ByteArrayOutputStream();
    var bytes = new byte[256];
    for (int index = 0; index < bytes.length; index++) {
      bytes[index] = (byte) index;
    }
    for (int piece = 0; piece < 4; piece++) {
      pieces.add(bytes);
      all.write(bytes);
    }
    output.close();
    assertArrayEquals(all.toByteArray(), stream.readAllBytes());
    assertEquals(-1, stream.read());
  }

  @Test
  void findsCommandsAfterLongRunsOfTextAndAcrossBlocks() throws Exception {
    var stream = output.output();
    var line = "x".repeat(BlockStream.BUFFER_BYTES - 1) + "\033[32mverde\033[0m\r\n";
    var text = line + "😀" + "a".repeat(512) + osc52("c", "copiato") + "\007\033[?1002h";
    send(text);
    expect(stream, text);
    assertEquals(List.of("copiato"), copied);

    send("abc\033[");
    expect(stream, "abc\033[");
    output.suspendMouse();
    send("m" + line);
    expect(stream, "m\033[?1000l" + line);
    output.close();
    assertEquals(-1, stream.read());
  }

  @Test
  void sendsShiftEnterAsEnterUnlessTheProgramAskedOtherwise() throws Exception {
    var stream = output.output();
    var keys = output.input();
    var shiftEnter = "\033[27;2;13~".getBytes(StandardCharsets.US_ASCII);
    keys.write(shiftEnter);
    keys.write("a\033[13;2u".getBytes(StandardCharsets.US_ASCII));
    assertEquals("\ra\033[13;2u", typed.toString(StandardCharsets.US_ASCII));

    // modifyOtherKeys, as xterm and vim use it.
    send("\033[>4;2mx");
    expect(stream, "\033[>4;2mx");
    typed.reset();
    keys.write(shiftEnter);
    assertEquals("\033[27;2;13~", typed.toString(StandardCharsets.US_ASCII));

    for (var reset : List.of("\033[>4m", "\033[>4;0m", "\033[>m", "\033c")) {
      send("\033[>4;1m" + reset + "y");
      expect(stream, "\033[>4;1m" + reset + "y");
      typed.reset();
      keys.write(shiftEnter);
      assertEquals("\r", typed.toString(StandardCharsets.US_ASCII), reset);
    }
  }

  @Test
  void copiesWhatTheProgramAsksToCopy() throws Exception {
    var stream = output.output();
    // Split in the middle of the sequence, with both terminators, a target and UTF-8.
    var first = osc52("c", "https://claude.com/cai/oauth?code=1") + "\007";
    send(first.substring(0, 9));
    send(first.substring(9));
    var second = osc52("", "è già copiato ✓") + "\033\\";
    send(second + "fine");
    expect(stream, first + second + "fine");
    assertEquals(List.of("https://claude.com/cai/oauth?code=1", "è già copiato ✓"), copied);
  }

  @Test
  void neverReadsOrEmptiesTheClipboardAndRefusesWrongTexts() throws Exception {
    var stream = output.output();
    var text = "\033]52;c;?\007" + "\033]52;c;\007" + "\033]52;c;!!non base64!!\007"
        + "\033]52;c\007" + "\033]0;titolo\007" + "\033]52;c;"
        + "A".repeat(ProgramOutput.MAX_COPIED_BYTES * 2) + "\007" + osc52("c", "ok") + "\007";
    send(text);
    expect(stream, text);
    assertEquals(List.of("ok"), copied, "only the last one is valid");
  }

  @Test
  void givesTheMouseBackOnlyBetweenTwoSequences() throws Exception {
    var stream = output.output();
    // Without a mode chosen by the program, there is nothing to do.
    output.suspendMouse();
    output.resumeMouse();
    send("\033[?1002h\033[?1006h");
    expect(stream, "\033[?1002h\033[?1006h");

    output.suspendMouse();
    expect(stream, "\033[?1000l");
    // A second request while suspended changes nothing.
    output.suspendMouse();
    send("x");
    expect(stream, "x");
    output.resumeMouse();
    expect(stream, "\033[?1002h");

    // In the middle of a sequence, the change waits for its end.
    send("\033[3");
    expect(stream, "\033[3");
    output.suspendMouse();
    send("1mrosso\033[0m");
    expect(stream, "1m\033[?1000lrosso\033[0m");
    // Inside a character of more than one byte too.
    var accented = "è".getBytes(StandardCharsets.UTF_8);
    pieces.add(new byte[]{accented[0]});
    expect(stream, "");
    assertEquals((byte) accented[0], (byte) stream.read());
    output.resumeMouse();
    pieces.add(new byte[]{accented[1]});
    assertEquals((byte) accented[1], (byte) stream.read());
    expect(stream, "\033[?1002h");
  }

  @Test
  void followsTheModeThatTheProgramChoosesLast() throws Exception {
    var stream = output.output();
    send("\033[?1000h");
    expect(stream, "\033[?1000h");
    output.suspendMouse();
    expect(stream, "\033[?1000l");
    // The program changes mode meanwhile: it has the mouse again, and keeps it.
    send("\033[?1003h");
    expect(stream, "\033[?1003h");
    output.resumeMouse();
    output.suspendMouse();
    expect(stream, "\033[?1000l");
    output.resumeMouse();
    expect(stream, "\033[?1003h");

    // A full reset, or a program that stops using the mouse, leaves nothing to restore.
    send("\033c");
    expect(stream, "\033c");
    output.suspendMouse();
    output.resumeMouse();
    send("\033[?9h\033[?1000;1006l");
    expect(stream, "\033[?9h\033[?1000;1006l");
    output.suspendMouse();
    send("fine");
    expect(stream, "fine");
  }

  @Test
  void reportsTheEndAndTheProblemsOfTheProgram() throws Exception {
    var stream = output.output();
    send("ultimo");
    pieces.add(new IOException("connessione persa"));
    expect(stream, "ultimo");
    assertEquals("connessione persa", assertThrows(IOException.class, stream::read).getMessage());
  }
}
