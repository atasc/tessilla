package app.tessilla.plugin.api;

import java.io.IOException;
import java.time.Duration;

/**
 * Files kept by a service that is not a host with a terminal, such as the buckets of an object storage.
 * Tessilla shows them in a tab of their own, beside the local files, with the same list, transfers,
 * editors and history of the operations as the files of a host. {@link AppWindow#openFiles} opens one.
 *
 * @since 1.1
 */
public interface FileStore {

  /**
   * Opens a connection, independent of the others. Tessilla calls it on a background thread, so it may
   * block, and opens more than one at a time for the transfers.
   */
  FileConnection open() throws IOException;

  /**
   * Title of the tab.
   */
  default String title() {
    return "";
  }

  /**
   * Text, without secrets, from which the plugin can create the store again after a restart, see
   * {@link Sessions#restoreFiles}. It also keeps the favorite folders apart. With an empty string the
   * tab is not saved.
   */
  default String key() {
    return "";
  }

  /**
   * Tells apart the account and the place of the files, so that incomplete downloads of different
   * stores are never mixed. With an empty string they are not kept after a transfer ends.
   */
  default String id() {
    return "";
  }

  /**
   * How long the links of {@link FileConnection#link} can last at most, or {@link Duration#ZERO} if the
   * store has none.
   */
  default Duration longestLink() {
    return Duration.ZERO;
  }

  /**
   * Whether the store has its own window for who can use its files, which Tessilla then opens in
   * place of the permissions and owners of a host.
   */
  default boolean editsAccess() {
    return false;
  }

  /**
   * Shows the window for who can use these files. Called on the JavaFX thread: the window opens its
   * own connections, on other threads, and must not wait for them.
   */
  default void editAccess(javafx.stage.Window owner, java.util.List<FileItem> items) {
    throw new UnsupportedOperationException();
  }
}
