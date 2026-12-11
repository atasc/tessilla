package app.tessilla.plugin;

import app.tessilla.files.FileSource;
import app.tessilla.files.FilesException;
import app.tessilla.files.RemoteFile;
import app.tessilla.files.RemoteFiles;
import app.tessilla.plugin.api.FileConnection;
import app.tessilla.plugin.api.FileItem;
import app.tessilla.plugin.api.FileStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

import static app.tessilla.i18n.Texts.tr;

/**
 * The files of a {@link FileStore} of a plugin, as Tessilla uses those of a host. A store writes every
 * file whole, and has neither links, nor permissions, nor commands.
 */
final class StoreFiles implements RemoteFiles {

  private static final Logger LOG = LoggerFactory.getLogger(StoreFiles.class);

  private final FileConnection connection;

  StoreFiles(FileConnection connection) {
    this.connection = connection;
  }

  /**
   * Where Tessilla finds the files of a store.
   */
  static FileSource source(FileStore store) {
    return new FileSource() {
      @Override
      public RemoteFiles open() throws IOException {
        return new StoreFiles(store.open());
      }

      @Override
      public boolean hasCommands() {
        return false;
      }

      @Override
      public boolean hasPermissions() {
        return false;
      }

      @Override
      public String id() {
        return store.id();
      }

      @Override
      public java.time.Duration longestLink() {
        return store.longestLink();
      }

      @Override
      public boolean editsAccess() {
        return store.editsAccess();
      }

      @Override
      public void editAccess(javafx.stage.Window owner, java.util.List<RemoteFile> files) {
        store.editAccess(owner, files.stream().map(StoreFiles::item).toList());
      }
    };
  }

  @Override
  public String home() throws IOException {
    return normalize(connection.home());
  }

  /**
   * A store has no links: only {@code .}, {@code ..} and repeated separators are taken away.
   */
  @Override
  public String resolve(String path) throws IOException {
    return normalize(path);
  }

  static String normalize(String path) {
    var parts = new ArrayDeque<String>();
    for (var part : path.split("/")) {
      if (part.isEmpty() || part.equals(".")) {
        continue;
      }
      if (part.equals("..")) {
        parts.pollLast();
      } else {
        parts.addLast(part);
      }
    }
    return "/" + String.join("/", parts);
  }

  @Override
  public List<RemoteFile> list(String folder) throws IOException {
    var files = new ArrayList<RemoteFile>();
    for (var item : connection.list(folder)) {
      describe(RemoteFiles.join(folder, item.name()), item).ifPresent(files::add);
    }
    return files;
  }

  @Override
  public Optional<RemoteFile> find(String path) throws IOException {
    var normalized = normalize(path);
    if (normalized.equals("/")) {
      // The root has no name, so it cannot be a RemoteFile, and is never changed.
      return Optional.empty();
    }
    return connection.find(normalized).flatMap(item -> describe(normalized, item));
  }

  /**
   * Every name of the folder comes with one answer.
   */
  @Override
  public List<String> findExisting(String folder, List<String> names) throws IOException {
    var found = new HashSet<String>();
    for (var item : connection.list(folder)) {
      found.add(item.name());
    }
    return names.stream().filter(found::contains).toList();
  }

  @Override
  public void makeFolder(String path) throws IOException {
    connection.makeFolder(path);
  }

  @Override
  public void makeFile(String path) throws IOException {
    if (find(path).isPresent()) {
      throw new FilesException(tr("sftpFiles.exists", RemoteFile.visible(path)));
    }
    try (var output = store(path, 0)) {
      output.commit();
    }
  }

  @Override
  public void move(RemoteFile file, String target) throws IOException {
    if (!target.equals(file.path())) {
      connection.move(item(file), target);
    }
  }

  @Override
  public void delete(RemoteFile file) throws IOException {
    connection.delete(item(file));
  }

  @Override
  public InputStream read(String path) throws IOException {
    return connection.read(path, 0);
  }

  @Override
  public InputStream read(String path, long offset) throws IOException {
    return connection.read(path, offset);
  }

  @Override
  public OutputStream append(String path, long offset, long size) throws IOException {
    throw new FilesException(tr("sftpFiles.cannotResume"));
  }

  @Override
  public OutputStream create(String path, long size) throws IOException {
    throw new FilesException(tr("remoteFiles.cannotStore"));
  }

  @Override
  public boolean storesWhole() {
    return true;
  }

  @Override
  public Stored store(String path, long size) throws IOException {
    var upload = connection.write(path, size);
    return new Stored() {
      @Override
      public void write(int b) throws IOException {
        upload.write(b);
      }

      @Override
      public void write(byte[] bytes, int offset, int length) throws IOException {
        upload.write(bytes, offset, length);
      }

      @Override
      public void flush() throws IOException {
        upload.flush();
      }

      @Override
      public void commit() throws IOException {
        upload.commit();
      }

      @Override
      public void close() throws IOException {
        upload.close();
      }
    };
  }

  /**
   * Stores have no permissions: nothing to keep.
   */
  @Override
  public void setPermissions(String path, int permissions) {
  }

  /**
   * The store chooses the time, when the file is written.
   */
  @Override
  public void setModified(String path, Instant modified) {
  }

  @Override
  public void changePermissions(RemoteFile file, int permissions, boolean contents) throws IOException {
    throw new FilesException(tr("storeFiles.noPermissions"));
  }

  @Override
  public void changeOwner(RemoteFile file, String owner, String group, boolean contents) throws IOException {
    throw new FilesException(tr("storeFiles.noPermissions"));
  }

  @Override
  public void remove(String path) throws IOException {
    var found = find(path);
    if (found.isPresent()) {
      delete(found.get());
    }
  }

  @Override
  public void removeFolder(String path) throws IOException {
    var found = find(path).filter(RemoteFile::folder);
    if (found.isPresent()) {
      if (!connection.list(path).isEmpty()) {
        throw new FilesException(tr("storeFiles.notEmpty", RemoteFile.visible(path)));
      }
      delete(found.get());
    }
  }

  @Override
  public void publish(String temporary, String target) throws IOException {
    throw new FilesException(tr("remoteFiles.cannotStore"));
  }

  @Override
  public boolean canReplace() {
    return false;
  }

  @Override
  public void publishOver(String temporary, String target) throws IOException {
    throw new FilesException(tr("remoteFiles.cannotStore"));
  }

  @Override
  public String link(RemoteFile file, java.time.Duration valid) throws IOException {
    return connection.link(item(file), valid);
  }

  @Override
  public boolean isOpen() {
    return connection.isOpen();
  }

  @Override
  public void close() throws IOException {
    connection.close();
  }

  /**
   * Leaves out a name that could point elsewhere, which the plugin should never give.
   */
  private static Optional<RemoteFile> describe(String path, FileItem item) {
    try {
      return Optional.of(new RemoteFile(item.name(), path, item.folder(), false, !item.folder(),
          item.folder() ? 0 : item.size(), item.modified() == null ? Instant.EPOCH : item.modified(), 0, ""));
    } catch (IllegalArgumentException _) {
      LOG.warn("A plugin gave a file name that is not safe, so it was left out");
      return Optional.empty();
    }
  }

  private static FileItem item(RemoteFile file) {
    return new FileItem(file.name(), file.path(), file.folder(), file.size(), file.modified());
  }
}
