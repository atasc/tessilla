package app.tessilla.plugin.api;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * One connection to a {@link FileStore}. Paths are absolute, with {@code /} as separator, and the root
 * is {@code /}. Tessilla uses a connection from one thread at a time, and every method may block.
 * Closing it from another thread must make a waiting method fail: that is how an operation is cancelled.
 *
 * <p>A message of an {@link IOException} is shown to the user as it is.
 *
 * @since 1.1
 */
public interface FileConnection extends AutoCloseable {

  /**
   * The folder shown first.
   */
  String home() throws IOException;

  /**
   * The contents of a folder.
   */
  List<FileItem> list(String folder) throws IOException;

  /**
   * Describes a file or a folder, or returns empty if there is none.
   */
  Optional<FileItem> find(String path) throws IOException;

  /**
   * Makes an empty folder. Fails if something is already there.
   */
  void makeFolder(String path) throws IOException;

  /**
   * Reads a file from the given position.
   */
  InputStream read(String path, long offset) throws IOException;

  /**
   * Writes a file whole, replacing the one with the same path if there is one. The file takes its place
   * only with {@link Upload#commit()}: closing the stream without it leaves everything as it was. The
   * connection can be used for other things while the stream is open.
   *
   * @param size exact number of bytes that will be written
   */
  Upload write(String path, long size) throws IOException;

  /**
   * Moves or renames a file, or a folder with its contents. Never replaces anything.
   */
  void move(FileItem item, String target) throws IOException;

  /**
   * Deletes a file, or a folder with its contents.
   */
  void delete(FileItem item) throws IOException;

  /**
   * A web address from which anyone who has it can download a file, without signing in, until it
   * expires. Only for the stores whose {@link FileStore#longestLink()} is not zero.
   *
   * @param valid how long it lasts, at most {@link FileStore#longestLink()}
   */
  default String link(FileItem item, Duration valid) throws IOException {
    throw new IOException("This store has no links");
  }

  /**
   * Whether the connection can still be used. A connection that is not open is replaced.
   */
  default boolean isOpen() {
    return true;
  }

  @Override
  void close() throws IOException;

  /**
   * The contents of a file being written.
   */
  abstract class Upload extends OutputStream {

    /**
     * Called once every byte was written: the file takes its place.
     */
    public abstract void commit() throws IOException;
  }
}
