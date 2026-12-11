package app.tessilla.s3;

import app.tessilla.plugin.api.FileConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static app.tessilla.s3.Strings.tr;

/**
 * Writes an object whole. A small one is sent in one request when it is committed; a large one in
 * parts while it is written, which S3 joins only when it is complete. Without the commit, nothing
 * changes and the parts sent are deleted.
 */
final class S3Upload extends FileConnection.Upload {

  private static final Logger LOG = LoggerFactory.getLogger(S3Upload.class);

  /**
   * Sent in one request up to this size; the smallest part S3 accepts is 5 MiB.
   */
  static final int SINGLE_LIMIT = 16 << 20;
  static final int MIN_PART = 8 << 20;
  /**
   * The most parts of an upload.
   */
  private static final int MAX_PARTS = 10_000;

  private final S3Client client;
  private final String bucket;
  private final String key;
  private final long size;
  private final byte[] buffer;
  private final List<String> tags = new ArrayList<>();
  private int filled;
  private long written;
  private String upload;
  private boolean done;

  S3Upload(S3Client client, String bucket, String key, long size) {
    if (size < 0) {
      throw new IllegalArgumentException("Negative size");
    }
    this.client = client;
    this.bucket = bucket;
    this.key = key;
    this.size = size;
    buffer = new byte[(int) (size <= SINGLE_LIMIT ? size : partSize(size))];
  }

  /**
   * Parts as small as possible, but not too many.
   */
  static long partSize(long size) {
    long part = Math.max(MIN_PART, (size + MAX_PARTS - 1) / MAX_PARTS);
    // Whole MiB.
    return (part + (1 << 20) - 1) >> 20 << 20;
  }

  @Override
  public void write(int b) throws IOException {
    write(new byte[] {(byte) b}, 0, 1);
  }

  @Override
  public void write(byte[] bytes, int offset, int length) throws IOException {
    if (done) {
      throw new IOException(tr("error.closed"));
    }
    if (written + length > size) {
      throw new IOException(tr("error.tooMuch", "/" + bucket + "/" + key));
    }
    while (length > 0) {
      int taken = Math.min(length, buffer.length - filled);
      System.arraycopy(bytes, offset, buffer, filled, taken);
      filled += taken;
      written += taken;
      offset += taken;
      length -= taken;
      // The last part waits for the commit, which may never come.
      if (filled == buffer.length && size > SINGLE_LIMIT && written < size) {
        sendPart();
      }
    }
  }

  private void sendPart() throws IOException {
    if (upload == null) {
      upload = client.startUpload(bucket, key);
    }
    var part = filled == buffer.length ? buffer : java.util.Arrays.copyOf(buffer, filled);
    tags.add(client.uploadPart(bucket, key, upload, tags.size() + 1, part));
    filled = 0;
  }

  @Override
  public void commit() throws IOException {
    if (done) {
      throw new IOException(tr("error.closed"));
    }
    if (written != size) {
      throw new IOException(tr("error.incomplete", "/" + bucket + "/" + key));
    }
    if (size <= SINGLE_LIMIT) {
      client.put(bucket, key, buffer);
    } else {
      sendPart();
      client.completeUpload(bucket, key, upload, tags);
    }
    done = true;
  }

  /**
   * Without a commit, deletes the parts that were sent.
   */
  @Override
  public void close() {
    if (done) {
      return;
    }
    done = true;
    if (upload != null) {
      abortQuietly(client, bucket, key, upload, null);
    }
  }

  static void abortQuietly(S3Client client, String bucket, String key, String upload, Exception problem) {
    // When the connection was closed to cancel the upload, another one cleans up.
    try (var open = client.isOpen() ? null : client.reopened()) {
      (open == null ? client : open).abortUpload(bucket, key, upload);
    } catch (IOException | RuntimeException e) {
      // A rule of the bucket can also delete them after some days.
      LOG.warn("Could not delete the parts of an incomplete upload: {}", e.getMessage());
      if (problem != null) {
        problem.addSuppressed(e);
      }
    }
  }
}
