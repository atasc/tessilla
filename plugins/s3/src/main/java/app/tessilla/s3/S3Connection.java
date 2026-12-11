package app.tessilla.s3;

import app.tessilla.plugin.api.FileConnection;
import app.tessilla.plugin.api.FileItem;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static app.tessilla.s3.Strings.tr;

/**
 * The buckets of an account as folders: {@code /bucket/folder/file} is the object {@code folder/file} of
 * {@code bucket}. A folder is a prefix of the keys that ends with {@code /}; an empty one is kept by an
 * empty object with that key, as the console of AWS does.
 */
final class S3Connection implements FileConnection {

  /**
   * Objects up to this size are copied in one request.
   */
  private static final long COPY_LIMIT = 5L << 30;
  private static final long COPY_PART = 1L << 30;

  private final S3Client client;
  private final Account account;

  S3Connection(S3Client client, Account account) {
    this.client = client;
    this.account = account;
  }

  /**
   * A path split into the bucket and the key, which is empty for the bucket itself.
   */
  record Place(String bucket, String key) {

    static Place of(String path) {
      var trimmed = path.replaceAll("^/+", "");
      int slash = trimmed.indexOf('/');
      return slash < 0 ? new Place(trimmed, "") : new Place(trimmed.substring(0, slash), trimmed.substring(slash + 1));
    }

    boolean root() {
      return bucket.isEmpty();
    }

    boolean bucketOnly() {
      return !bucket.isEmpty() && key.isEmpty();
    }

    /**
     * The start of the keys inside this folder.
     */
    String prefix() {
      return key.isEmpty() || key.endsWith("/") ? key : key + "/";
    }

    String path() {
      return "/" + bucket + (key.isEmpty() ? "" : "/" + key);
    }
  }

  @Override
  public String home() {
    return "/" + account.bucket();
  }

  @Override
  public List<FileItem> list(String folder) throws IOException {
    var place = Place.of(folder);
    if (place.root()) {
      return buckets();
    }
    var items = new ArrayList<FileItem>();
    var prefix = place.prefix();
    var next = "";
    do {
      var page = client.list(place.bucket(), prefix, "/", next, 0);
      for (var sub : page.prefixes()) {
        var name = sub.substring(prefix.length(), sub.length() - 1);
        items.add(new FileItem(name, join(folder, name), true, 0, Instant.EPOCH));
      }
      for (var entry : page.entries()) {
        var name = entry.key().substring(prefix.length());
        // The object that keeps the folder.
        if (!name.isEmpty()) {
          items.add(new FileItem(name, join(folder, name), false, entry.size(), entry.modified()));
        }
      }
      next = page.next();
    } while (!next.isEmpty());
    if (items.isEmpty() && !place.bucketOnly() && !isFolder(place)) {
      throw new IOException(tr("error.missing", folder));
    }
    return items;
  }

  /**
   * Every bucket of the account. An account that may not list them sees only its own.
   */
  private List<FileItem> buckets() throws IOException {
    try {
      return client.listBuckets().stream()
          .map(bucket -> new FileItem(bucket.name(), "/" + bucket.name(), true, 0, bucket.created()))
          .toList();
    } catch (S3Exception e) {
      if (e.status() != 403 || account.bucket().isEmpty()) {
        throw e;
      }
      var own = Place.of(account.bucket()).bucket();
      return List.of(new FileItem(own, "/" + own, true, 0, Instant.EPOCH));
    }
  }

  @Override
  public Optional<FileItem> find(String path) throws IOException {
    var place = Place.of(path);
    if (place.root()) {
      return Optional.empty();
    }
    var name = path.substring(path.lastIndexOf('/') + 1);
    if (place.bucketOnly()) {
      return client.bucketExists(place.bucket())
          ? Optional.of(new FileItem(place.bucket(), place.path(), true, 0, Instant.EPOCH)) : Optional.empty();
    }
    var object = client.head(place.bucket(), place.key());
    if (object.isPresent()) {
      return Optional.of(new FileItem(name, place.path(), false, object.get().size(), object.get().modified()));
    }
    return isFolder(place) ? Optional.of(new FileItem(name, place.path(), true, 0, Instant.EPOCH))
        : Optional.empty();
  }

  /**
   * Whether some key starts with the folder.
   */
  private boolean isFolder(Place place) throws IOException {
    var page = client.list(place.bucket(), place.prefix(), "/", "", 1);
    return !page.entries().isEmpty() || !page.prefixes().isEmpty();
  }

  @Override
  public void makeFolder(String path) throws IOException {
    var place = Place.of(path);
    if (place.root()) {
      throw new IOException(tr("error.root"));
    }
    if (place.bucketOnly()) {
      client.createBucket(place.bucket());
      return;
    }
    if (find(path).isPresent()) {
      throw new IOException(tr("error.exists", path));
    }
    client.put(place.bucket(), place.prefix(), new byte[0]);
  }

  @Override
  public InputStream read(String path, long offset) throws IOException {
    var place = fileOf(path);
    return client.get(place.bucket(), place.key(), offset);
  }

  @Override
  public String link(FileItem item, java.time.Duration valid) throws IOException {
    var place = fileOf(item.path());
    return client.link(place.bucket(), place.key(), valid);
  }

  @Override
  public Upload write(String path, long size) throws IOException {
    var place = fileOf(path);
    return new S3Upload(client, place.bucket(), place.key(), size);
  }

  @Override
  public void move(FileItem item, String target) throws IOException {
    var from = Place.of(item.path());
    var to = Place.of(target);
    if (from.bucketOnly() || from.root() || to.root() || to.bucketOnly()) {
      throw new IOException(tr("error.moveBucket"));
    }
    if (find(target).isPresent()) {
      throw new IOException(tr("error.exists", target));
    }
    if (!item.folder()) {
      copy(from.bucket(), from.key(), item.size(), to.bucket(), to.key());
      client.delete(from.bucket(), from.key());
      return;
    }
    if (to.bucket().equals(from.bucket()) && to.prefix().startsWith(from.prefix())) {
      throw new IOException(tr("error.moveInside", item.path()));
    }
    // First every copy, then the deletes: a failure never loses a file.
    var keys = allKeys(from.bucket(), from.prefix());
    for (var entry : keys) {
      copy(from.bucket(), entry.key(), entry.size(), to.bucket(), to.prefix() + entry.key().substring(from.prefix().length()));
    }
    deleteAll(from.bucket(), keys.stream().map(S3Client.Entry::key).toList());
  }

  /**
   * Copies inside the service, in parts for the largest objects.
   */
  private void copy(String fromBucket, String fromKey, long size, String bucket, String key) throws IOException {
    if (size <= COPY_LIMIT) {
      client.copy(fromBucket, fromKey, bucket, key);
      return;
    }
    var upload = client.startUpload(bucket, key);
    try {
      var tags = new ArrayList<String>();
      for (long first = 0; first < size; first += COPY_PART) {
        tags.add(client.copyPart(fromBucket, fromKey, first, Math.min(size, first + COPY_PART) - 1, bucket, key,
            upload, tags.size() + 1));
      }
      client.completeUpload(bucket, key, upload, tags);
    } catch (IOException | RuntimeException e) {
      S3Upload.abortQuietly(client, bucket, key, upload, e);
      throw e;
    }
  }

  @Override
  public void delete(FileItem item) throws IOException {
    var place = Place.of(item.path());
    if (place.root()) {
      throw new IOException(tr("error.root"));
    }
    if (!item.folder()) {
      client.delete(place.bucket(), place.key());
      return;
    }
    deleteAll(place.bucket(), allKeys(place.bucket(), place.prefix()).stream().map(S3Client.Entry::key).toList());
    if (place.bucketOnly()) {
      client.deleteBucket(place.bucket());
    }
  }

  private List<S3Client.Entry> allKeys(String bucket, String prefix) throws IOException {
    var keys = new ArrayList<S3Client.Entry>();
    var next = "";
    do {
      var page = client.list(bucket, prefix, "", next, 0);
      keys.addAll(page.entries());
      next = page.next();
    } while (!next.isEmpty());
    return keys;
  }

  private void deleteAll(String bucket, List<String> keys) throws IOException {
    for (int start = 0; start < keys.size(); start += S3Client.DELETE_BATCH) {
      client.delete(bucket, keys.subList(start, Math.min(keys.size(), start + S3Client.DELETE_BATCH)));
    }
  }

  /**
   * A path that can be an object.
   */
  private static Place fileOf(String path) throws IOException {
    var place = Place.of(path);
    if (place.root() || place.bucketOnly() || place.key().endsWith("/")) {
      throw new IOException(tr("error.notFile", path));
    }
    return place;
  }

  private static String join(String folder, String name) {
    return folder.endsWith("/") ? folder + name : folder + "/" + name;
  }

  @Override
  public boolean isOpen() {
    return client.isOpen();
  }

  @Override
  public void close() {
    client.close();
  }
}
