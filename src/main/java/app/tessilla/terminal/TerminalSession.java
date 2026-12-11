package app.tessilla.terminal;

import app.tessilla.files.FileSource;
import app.tessilla.ssh.PortForwards;
import io.github.vlaaad.ghosttyfx.Terminal;

import java.util.Optional;
import java.util.OptionalInt;

import static app.tessilla.i18n.Texts.tr;

/**
 * A terminal backend, local or remote. Closing it must be idempotent and must not block.
 */
public interface TerminalSession extends Terminal {

  /**
   * Exit code of the attached program, or empty while it runs or when it is unknown.
   */
  OptionalInt exitCode();

  /**
   * Whether closing the session now would interrupt a program started by the user.
   */
  boolean busy();

  /**
   * Access to the files of the remote host, or empty for local sessions.
   */
  default Optional<FileSource> files() {
    return Optional.empty();
  }

  /**
   * Ports forwarded by the connection, or empty for local sessions.
   */
  default Optional<PortForwards> forwards() {
    return Optional.empty();
  }

  @Override
  void close();

  /**
   * Opens sessions of one kind.
   */
  @FunctionalInterface
  interface Factory {

    /**
     * Called on a background thread, so it may block. It is interrupted when the pane closes.
     */
    TerminalSession open(int columns, int rows, UserPrompts prompts) throws Exception;

    /**
     * Title shown until the program sets one, or an empty string.
     */
    default String title() {
      return "";
    }

    /**
     * Text, without secrets, from which this factory can be created again after a restart.
     */
    default String key() {
      return "";
    }

    /**
     * Name of the action that opens a new session after this one ends.
     */
    default String restartLabel() {
      return tr("terminalSession.restart");
    }

    /**
     * Whether these sessions are connections to a host, which Space opens again after they end.
     */
    default boolean reconnects() {
      return false;
    }

    /**
     * Whether these sessions have no terminal, only {@link TerminalSession#files}: their pane shows
     * the files alone, beside the local ones.
     */
    default boolean filesOnly() {
      return false;
    }
  }
}
