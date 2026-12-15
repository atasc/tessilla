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
  /**
   * The clocks of this computer and of the service can differ by this much.
   */
  private static final long LOST_MARGIN_SECONDS = 300;
  /**
   * Milliseconds before each look for an upload whose start was lost.
   */
  private static final long[] LOST_WAITS = {0, 1_000, 3_000};

  private final S3Client client;
  private final String bucket;
  private final String key;
  private final long size;
  private final byte[] buffer;
  private final List<String> tags = new ArrayList<>();
  private int filled;
  private long written;
  private String upload;
  /**
   * When the upload in parts was asked for, or null. If its answer was lost, it is found by this.
   */
  private java.time.Instant starting;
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
      starting = java.time.Instant.now();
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
    } else if (starting != null) {
      abortLost();
    }
  }

  /**
   * Cancelled while the upload was starting: the service may have started it without the answer
   * arriving, or may start it a moment later. Those of the same key started since then are this one,
   * or another of this user cancelled the same way: none of them would ever be completed. They are
   * looked for a few times, on another thread, so that cancelling does not wait.
   */
  private void abortLost() {
    var since = starting.minusSeconds(LOST_MARGIN_SECONDS);
    // A client of its own: the one of the upload is being closed to cancel it, maybe right now.
    var cleaner = client.reopened();
    Thread.ofVirtual().name("s3-cleanup").start(() -> {
      try {
        for (var wait : LOST_WAITS) {
          Thread.sleep(wait);
          boolean found = false;
          for (var lost : cleaner.openUploads(bucket, key)) {
            if (!lost.started().isBefore(since)) {
              cleaner.abortUpload(bucket, key, lost.id());
              found = true;
            }
          }
          if (found) {
            return;
          }
        }
      } catch (IOException | RuntimeException e) {
        LOG.warn("Could not look for the parts of an incomplete upload: {}", e.getMessage());
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      } finally {
        cleaner.close();
      }
    });
  }

  static void abortQuietly(S3Client client, String bucket, String key, String upload, Exception problem) {
    try {
      abort(client, bucket, key, upload);
    } catch (IOException | RuntimeException e) {
      // The connection is closed to cancel the upload on another thread, which can happen while it
      // deletes the parts: then another one deletes them.
      if (!client.isOpen()) {
        try (var fresh = client.reopened()) {
          fresh.abortUpload(bucket, key, upload);
          return;
        } catch (IOException | RuntimeException again) {
          e.addSuppressed(again);
        }
      }
      // A rule of the bucket can also delete them after some days.
      LOG.warn("Could not delete the parts of an incomplete upload: {}", e.getMessage());
      if (problem != null) {
        problem.addSuppressed(e);
      }
    }
  }

  /**
   * Deletes the parts, with another connection when this one was closed to cancel the upload.
   */
  private static void abort(S3Client client, String bucket, String key, String upload) throws IOException {
    if (client.isOpen()) {
      client.abortUpload(bucket, key, upload);
    } else {
      try (var fresh = client.reopened()) {
        fresh.abortUpload(bucket, key, upload);
      }
    }
  }
}
