package app.tessilla.files;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static app.tessilla.i18n.Texts.tr;

/**
 * Files of a remote host, through one channel. All the methods wait for the server. Closing it from
 * another thread makes a waiting method fail, which is how operations are cancelled.
 */
public interface RemoteFiles extends AutoCloseable {

  /**
   * Deeper folders are refused, because a server could otherwise make them endless.
   */
  int MAX_DEPTH = 100;

  /**
   * The bits of the permissions that are read and changed: never the special ones, like setuid.
   */
  int PERMISSION_BITS = 0777;

  /**
   * The initial folder, usually the user's home.
   */
  default String home() throws IOException {
    return resolve(".");
  }

  /**
   * Returns the absolute path, without links.
   */
  String resolve(String path) throws IOException;

  /**
   * Lists a folder. Entries with a name that is not safe are left out.
   */
  List<RemoteFile> list(String folder) throws IOException;

  /**
   * Describes a file without following its last link, or returns empty if there is none.
   */
  Optional<RemoteFile> find(String path) throws IOException;

  /**
   * Returns which of the names exist in a folder, in the same order, as {@link #find} would. They are
   * checked together, because waiting for one answer at a time takes seconds on a distant server.
   * An implementation builds the answer with {@link #inGroups}.
   */
  List<String> findExisting(String folder, List<String> names) throws IOException;

  /**
   * Looks for one group of names, and adds the ones that exist to {@code existing}, in order.
   */
  @FunctionalInterface
  interface Group {
    void find(List<String> names, List<String> existing) throws IOException;
  }

  /**
   * Asks about the names in groups of at most {@code together} and collects the answers. Every way
   * of reaching a server asks about several names at once, but each has its own limit: SFTP counts
   * the requests it leaves unanswered, a shell the length of the command.
   */
  static List<String> inGroups(int together, List<String> names, Group group) throws IOException {
    var existing = new ArrayList<String>();
    for (int start = 0; start < names.size(); start += together) {
      group.find(names.subList(start, Math.min(names.size(), start + together)), existing);
    }
    return existing;
  }

  void makeFolder(String path) throws IOException;

  /**
   * Makes an empty file, with the usual permissions of the server. Never replaces anything.
   */
  void makeFile(String path) throws IOException;

  /**
   * Renames a file inside its folder. Never replaces another file.
   */
  default void rename(RemoteFile file, String newName) throws IOException {
    move(file, join(parentOf(file.path()), RemoteFile.checkName(newName)));
  }

  /**
   * Moves a file, or a folder with its contents, to another path. Never replaces anything.
   */
  void move(RemoteFile file, String target) throws IOException;

  /**
   * Deletes a file, or a folder with its contents. Links are deleted, but never followed.
   */
  void delete(RemoteFile file) throws IOException;

  /**
   * Reads a file. Nothing else can use this channel until the stream is closed.
   */
  InputStream read(String path) throws IOException;

  /**
   * Like {@link #read(String)}, from the given position.
   */
  InputStream read(String path, long offset) throws IOException;

  /**
   * Continues a file whose size is {@code offset}, which must have been checked. Nothing else can
   * use this channel until the stream is closed.
   *
   * @param size exact number of bytes that will be added
   */
  OutputStream append(String path, long offset, long size) throws IOException;

  /**
   * Creates a file that only its owner can read. Fails if it exists. Nothing else can use this
   * channel until the stream is closed.
   *
   * @param size exact number of bytes that will be written, which some protocols need in advance
   */
  OutputStream create(String path, long size) throws IOException;

  /**
   * Sets the permissions, if the server supports them.
   */
  void setPermissions(String path, int permissions) throws IOException;

  /**
   * Sets the time of the last change. It is only useful to compare files, so a refusal is not an error.
   */
  void setModified(String path, Instant modified) throws IOException;

  /**
   * Changes the permissions, but not the special ones, like setuid. Links are refused.
   *
   * @param contents whether to also change the contents of a folder, without following links. The
   *                 folders then also get the permission to be opened by those who can read them.
   */
  void changePermissions(RemoteFile file, int permissions, boolean contents) throws IOException;

  /**
   * Changes the owner or the group; an empty string leaves it as it is. Links are refused.
   *
   * @param contents whether to also change the contents of a folder, without following links
   */
  void changeOwner(RemoteFile file, String owner, String group, boolean contents) throws IOException;

  void remove(String path) throws IOException;

  /**
   * Deletes a folder, only if it is empty.
   */
  void removeFolder(String path) throws IOException;

  /**
   * Moves a complete file to its place, which must be free.
   */
  void publish(String temporary, String target) throws IOException;

  /**
   * Whether the server can replace a file in one step.
   */
  boolean canReplace();

  /**
   * Moves a complete file over another one in one step, so one of the two is always in place.
   */
  void publishOver(String temporary, String target) throws IOException;

  /**
   * Whether files are written whole with {@link #store}, instead of with a temporary name that is
   * then moved. Such stores cannot continue a file, nor move one cheaply, but never show an incomplete one.
   */
  default boolean storesWhole() {
    return false;
  }

  /**
   * Writes a file whole, replacing the one in its place. It appears only with {@link Stored#commit}.
   * Only for the stores that {@link #storesWhole}. Unlike the other streams, it lets the channel be used
   * while it is open.
   *
   * @param size exact number of bytes that will be written
   */
  default Stored store(String path, long size) throws IOException {
    throw new FilesException(tr("remoteFiles.cannotStore"));
  }

  /**
   * The contents of a file written by {@link #store}.
   */
  abstract class Stored extends OutputStream {

    /**
     * Called once every byte was written: the file takes its place. Closing without it changes nothing.
     */
    public abstract void commit() throws IOException;
  }

  /**
   * A web address from which anyone can download a file until it expires, where the source has
   * {@link FileSource#longestLink links}.
   */
  default String link(RemoteFile file, java.time.Duration valid) throws IOException {
    throw new FilesException(tr("remoteFiles.noLinks"));
  }

  boolean isOpen();

  @Override
  void close() throws IOException;

  static String join(String folder, String name) {
    return folder.endsWith("/") ? folder + name : folder + "/" + name;
  }

  /**
   * The folder that contains a path, which for the root is the root itself.
   */
  static String parentOf(String path) {
    int slash = path.lastIndexOf('/');
    return slash <= 0 ? "/" : path.substring(0, slash);
  }

  /**
   * A change on a link would act on another file, maybe in another folder.
   */
  static void checkNotLink(RemoteFile file) throws FilesException {
    if (file.link()) {
      throw new FilesException(tr("remoteFiles.link", file.label()));
    }
  }

  /**
   * The permissions for a folder: whoever can read it can also open it.
   */
  static int forFolder(int permissions) {
    return permissions | (permissions & 0444) >> 2;
  }

  static void checkDepth(int depth) throws FilesException {
    if (depth > MAX_DEPTH) {
      throw new FilesException(tr("remoteFiles.tooDeep"));
    }
  }
}
