package app.tessilla.plugin;

import app.tessilla.files.FileSource;
import app.tessilla.plugin.api.FileStore;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.terminal.UserPrompts;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CountDownLatch;

import static app.tessilla.i18n.Texts.tr;

/**
 * Tabs with the files of the stores of plugins. Their pane shows only the files: the terminal behind
 * them has nothing to show, and ends only when the tab is closed.
 */
public final class StoreSessions {

  private StoreSessions() {
  }

  /**
   * Shows the files of a store.
   */
  public static TerminalSession.Factory of(FileStore store) {
    var source = StoreFiles.source(store);
    return new Factory() {
      @Override
      public TerminalSession open(int columns, int rows, UserPrompts prompts) {
        return new FilesOnly(source);
      }

      @Override
      public String title() {
        return store.title();
      }

      @Override
      public String key() {
        return store.key();
      }
    };
  }

  /**
   * Stands for a saved tab of a store that cannot be created again, for example because its plugin
   * forgot it. It keeps the key, so that the tab is saved again as it was.
   */
  public static TerminalSession.Factory unavailable(String key, String problem) {
    return new Factory() {
      @Override
      public TerminalSession open(int columns, int rows, UserPrompts prompts) throws IOException {
        throw new IOException(problem);
      }

      @Override
      public String key() {
        return key;
      }
    };
  }

  private interface Factory extends TerminalSession.Factory {

    @Override
    default boolean filesOnly() {
      return true;
    }

    @Override
    default String restartLabel() {
      return tr("storeSessions.reopen");
    }
  }

  /**
   * A session without a program.
   */
  private static final class FilesOnly implements TerminalSession {

    private final FileSource source;
    private final CountDownLatch closed = new CountDownLatch(1);

    private FilesOnly(FileSource source) {
      this.source = source;
    }

    @Override
    public InputStream output() {
      return new InputStream() {
        @Override
        public int read() throws IOException {
          waitForClose();
          return -1;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
          waitForClose();
          return -1;
        }
      };
    }

    private void waitForClose() throws InterruptedIOException {
      try {
        closed.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new InterruptedIOException();
      }
    }

    @Override
    public OutputStream input() {
      return OutputStream.nullOutputStream();
    }

    @Override
    public OptionalInt exitCode() {
      return OptionalInt.empty();
    }

    @Override
    public boolean busy() {
      return false;
    }

    @Override
    public Optional<FileSource> files() {
      return closed.getCount() == 0 ? Optional.empty() : Optional.of(source);
    }

    @Override
    public void close() {
      closed.countDown();
    }
  }
}
