package app.tessilla.terminal;

import io.github.vlaaad.ghosttyfx.Terminal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;

/**
 * The output of a program on its way to the screen, unchanged. Along the way:
 * <ul>
 *   <li>text that the program copies with OSC 52 goes to {@code onCopy}. Requests to read the
 *       clipboard get no answer: a program must never see what the user copied elsewhere;</li>
 *   <li>Shift+Enter reaches the program as Enter, as in the other terminals, unless the program
 *       asked to tell the two apart. The screen sends {@code CSI 27;2;13~} for it, which programs
 *       that did not ask, such as a shell or {@code journalctl}, print as text.</li>
 * </ul>
 * The screen must read the output from one thread only.
 */
public final class ProgramOutput implements DelegatingTerminal {

  /**
   * Longer texts are not copied: a program cannot fill the memory.
   */
  static final int MAX_COPIED_BYTES = 1024 * 1024;
  private static final int ESC = 0x1b;
  private static final int BEL = 0x07;
  /**
   * What the screen sends for Shift+Enter, in the form of the xterm option modifyOtherKeys.
   */
  private static final byte[] SHIFT_ENTER = "\033[27;2;13~".getBytes(StandardCharsets.US_ASCII);

  private enum State {TEXT, ESCAPE, ESCAPE_INTERMEDIATE, CSI, OSC, OSC_ESCAPE, STRING, STRING_ESCAPE}

  private sealed interface Item {
  }

  private record Data(byte[] bytes) implements Item {
  }

  private record Failure(IOException problem) implements Item {
  }

  private enum Signal implements Item {END}

  private final Terminal terminal;
  private final Consumer<String> onCopy;
  private final LinkedBlockingQueue<Item> items = new LinkedBlockingQueue<>();
  private final Stream stream = new Stream();
  private boolean started;
  /**
   * Whether the program turned on modifyOtherKeys, and so understands {@link #SHIFT_ENTER}. Read by
   * the thread that writes to the program.
   */
  private volatile boolean otherKeys;

  /**
   * @param onCopy receives the text copied by the program, on the thread that reads the output
   */
  public ProgramOutput(Terminal terminal, Consumer<String> onCopy) {
    this.terminal = terminal;
    this.onCopy = onCopy;
  }

  /**
   * Closing it ends its output, and the thread that copies it, after the last bytes.
   */
  @Override
  public Terminal terminal() {
    return terminal;
  }

  /**
   * The keys typed, one key in each write, as the screen does.
   */
  @Override
  public OutputStream input() throws Exception {
    var input = terminal.input();
    return new OutputStream() {
      @Override
      public void write(int value) throws IOException {
        input.write(value);
      }

      @Override
      public void write(byte[] bytes, int offset, int length) throws IOException {
        if (!otherKeys && Arrays.equals(bytes, offset, offset + length, SHIFT_ENTER, 0, SHIFT_ENTER.length)) {
          input.write('\r');
        } else {
          input.write(bytes, offset, length);
        }
      }

      @Override
      public void flush() throws IOException {
        input.flush();
      }

      @Override
      public void close() throws IOException {
        input.close();
      }
    };
  }

  @Override
  public synchronized InputStream output() throws Exception {
    if (!started) {
      BlockStream.copyInto(terminal.output(), "tessilla-program-output", new BlockStream.Blocks() {
        @Override
        public void arrived(byte[] block) {
          items.add(new Data(block));
        }

        @Override
        public void end() {
          items.add(Signal.END);
        }

        @Override
        public void failure(IOException problem) {
          items.add(new Failure(problem));
        }
      });
      started = true;
    }
    return stream;
  }

  /**
   * Reads the items in order, and looks for the sequences that matter here.
   */
  private final class Stream extends BlockStream {

    private State state = State.TEXT;
    private final StringBuilder parameters = new StringBuilder();
    private final ByteArrayOutputStream command = new ByteArrayOutputStream();
    private boolean commandTooLong;

    @Override
    protected void fetch() throws IOException {
      switch (take(items)) {
        case Data(var bytes) -> scan(bytes);
        case Failure(var problem) -> failed(problem);
        case Signal.END -> ended();
      }
    }

    /**
     * Passes the block on as it is, instead of copying it again: a terminal that writes a lot copies
     * enough already.
     */
    private void scan(byte[] bytes) {
      for (int index = 0; index < bytes.length; index++) {
        // In ordinary text only ESC starts a sequence.
        if (state != State.TEXT || bytes[index] == ESC) {
          accept(bytes[index] & 0xff);
        }
      }
      add(bytes);
    }

    private void accept(int value) {
      // These stop any sequence, as on a real terminal.
      if (value == 0x18 || value == 0x1a) {
        state = State.TEXT;
        return;
      }
      switch (state) {
        case TEXT -> {
          if (value == ESC) {
            state = State.ESCAPE;
          }
        }
        case ESCAPE -> escape(value);
        case ESCAPE_INTERMEDIATE -> {
          if (value >= 0x30) {
            state = State.TEXT;
          }
        }
        case CSI -> {
          if (value >= 0x40 && value <= 0x7e) {
            csi((char) value);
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
          // With a full reset the keys go back to normal.
          otherKeys = false;
          state = State.TEXT;
        }
        case ESC -> state = State.ESCAPE;
        default -> state = value >= 0x20 && value <= 0x2f ? State.ESCAPE_INTERMEDIATE : State.TEXT;
      }
    }

    private void csi(char last) {
      // Avoid building a String for every colour or cursor change.
      if (last == 'm' && !parameters.isEmpty() && parameters.charAt(0) == '>') {
        keys(parameters.substring(1));
      }
    }

    /**
     * {@code CSI > 4 ; n m} sets modifyOtherKeys to n, and {@code CSI > 4 m} or {@code CSI > m}
     * resets it.
     */
    private void keys(String text) {
      var parts = text.split(";", -1);
      if (text.isEmpty() || parts[0].equals("4")) {
        otherKeys = parts.length > 1 && !parts[1].isEmpty() && !parts[1].equals("0");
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
