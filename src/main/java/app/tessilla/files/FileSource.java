package app.tessilla.files;

import java.io.IOException;

import static app.tessilla.i18n.Texts.tr;

/**
 * Opens channels to the files of a host, on a connection that is already authenticated.
 */
@FunctionalInterface
public interface FileSource {

  /**
   * Opens a new channel, independent of the others. It may block.
   */
  RemoteFiles open() throws IOException;

  /**
   * Opens a new channel for commands, as the user of the files. It may block.
   */
  default ServerShell openShell() throws IOException {
    throw new FilesException(tr("fileSource.noCommands"));
  }

  /**
   * Whether {@link #openShell} can run commands, as it can on every host reached with SSH.
   */
  default boolean hasCommands() {
    return true;
  }

  /**
   * Whether the files have Unix permissions and owners that can be changed.
   */
  default boolean hasPermissions() {
    return true;
  }

  /**
   * Start of the URLs of the files, without secrets, or an empty string if there are none.
   */
  default String url() {
    return "";
  }

  /**
   * Keeps the connection open until it is closed.
   */
  interface Hold extends AutoCloseable {

    @Override
    void close();
  }

  /**
   * Asks to keep the connection open, also after its terminal is closed, to finish something like
   * removing an incomplete file. It only lasts a short time after that, so a server that does not
   * answer cannot keep the connection open. Fails if the connection was already given up.
   */
  default Hold hold() throws IOException {
    return () -> {
    };
  }

  /**
   * Identifies the server and the user, so that incomplete files of different hosts are never
   * mixed. If it is an empty string, they are not kept after a transfer ends.
   */
  default String id() {
    return "";
  }
}
