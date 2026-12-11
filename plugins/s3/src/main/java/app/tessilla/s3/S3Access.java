package app.tessilla.s3;

import app.tessilla.plugin.api.FileItem;
import app.tessilla.s3.Acl.Grantee;
import app.tessilla.s3.Acl.Permission;
import app.tessilla.s3.S3Connection.Place;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

import static app.tessilla.s3.Strings.tr;

/**
 * Reads and changes who can use buckets, files and all the files of folders.
 */
final class S3Access {

  /**
   * What the window shows first, for the first of the chosen items.
   *
   * @param acl      the list of the item, or of a file inside the folder
   * @param usesAcls false if the bucket has its lists off, and only its policy decides
   */
  record Shown(Acl acl, boolean usesAcls) {
  }

  private final S3Client client;

  S3Access(S3Client client) {
    this.client = client;
  }

  Shown read(FileItem item) throws IOException {
    var place = place(item);
    var uses = client.usesAcls(place.bucket());
    if (place.bucketOnly()) {
      return new Shown(client.acl(place.bucket(), ""), uses);
    }
    if (!item.folder()) {
      return new Shown(client.acl(place.bucket(), place.key()), uses);
    }
    // A folder has no list of its own: the first file inside it stands for the others.
    var page = client.list(place.bucket(), place.prefix(), "", "", 1);
    if (!page.entries().isEmpty()) {
      return new Shown(client.acl(place.bucket(), page.entries().getFirst().key()), uses);
    }
    var bucket = client.acl(place.bucket(), "");
    return new Shown(Acl.privateTo(bucket.owner()), uses);
  }

  /**
   * Gives each item the grants of {@code wanted}, the owner of each keeping what the owner of
   * {@code wanted} had.
   *
   * @param contents   for buckets, whether also all their files; the files of folders always are
   * @param onProgress the number of the files and buckets changed so far
   * @return how many were changed
   */
  int apply(List<FileItem> items, Acl wanted, boolean contents, IntConsumer onProgress, BooleanSupplier stopped)
      throws IOException {
    int done = 0;
    for (var item : items) {
      var place = place(item);
      if (place.bucketOnly()) {
        check(stopped);
        var owner = client.acl(place.bucket(), "").owner();
        client.setAcl(place.bucket(), "", wanted.forOwner(owner));
        onProgress.accept(++done);
        if (contents) {
          done = applyInside(place.bucket(), "", wanted, done, onProgress, stopped);
        }
      } else if (item.folder()) {
        done = applyInside(place.bucket(), place.prefix(), wanted, done, onProgress, stopped);
      } else {
        check(stopped);
        applyTo(place.bucket(), place.key(), wanted);
        onProgress.accept(++done);
      }
    }
    return done;
  }

  private int applyInside(String bucket, String prefix, Acl wanted, int done, IntConsumer onProgress,
                          BooleanSupplier stopped) throws IOException {
    var next = "";
    do {
      var page = client.list(bucket, prefix, "", next, 0);
      for (var entry : page.entries()) {
        check(stopped);
        applyTo(bucket, entry.key(), wanted);
        onProgress.accept(++done);
      }
      next = page.next();
    } while (!next.isEmpty());
    return done;
  }

  private void applyTo(String bucket, String key, Acl wanted) throws IOException {
    var owner = client.acl(bucket, key).owner();
    client.setAcl(bucket, key, objectOnly(wanted.forOwner(owner)));
  }

  /**
   * Writing has a meaning only for buckets: an object is written by those who can write its bucket.
   */
  private static Acl objectOnly(Acl acl) {
    var grants = new LinkedHashMap<Grantee, Set<Permission>>();
    acl.grants().forEach((grantee, permissions) -> {
      var kept = EnumSet.copyOf(permissions);
      kept.remove(Permission.WRITE);
      grants.put(grantee, kept);
    });
    return new Acl(acl.owner(), grants);
  }

  private static Place place(FileItem item) throws IOException {
    var place = Place.of(item.path());
    if (place.root()) {
      throw new IOException(tr("access.root"));
    }
    return place;
  }

  private static void check(BooleanSupplier stopped) throws InterruptedIOException {
    if (stopped.getAsBoolean()) {
      throw new InterruptedIOException(tr("access.stopped"));
    }
  }
}
