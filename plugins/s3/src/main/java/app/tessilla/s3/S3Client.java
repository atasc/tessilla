package app.tessilla.s3;

import org.w3c.dom.Element;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentMap;

import static app.tessilla.s3.Strings.tr;

/**
 * The requests of S3 that the plugin uses, signed, on one HTTP client. Closing it stops the requests
 * that are waiting. Thread-safe.
 */
final class S3Client implements AutoCloseable {

  /**
   * The most keys that one request can delete.
   */
  static final int DELETE_BATCH = 1000;
  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(30);
  /**
   * Errors that mean that the bucket is in another region, which the answer names.
   */
  private static final Set<String> WRONG_REGION = Set.of("PermanentRedirect", "AuthorizationHeaderMalformed",
      "IllegalLocationConstraintException");

  /**
   * A bucket.
   */
  record Bucket(String name, Instant created) {
  }

  /**
   * An object.
   */
  record Entry(String key, long size, Instant modified) {
  }

  /**
   * One page of the contents of a bucket.
   *
   * @param prefixes the folders, as keys that end with the delimiter
   * @param next     where the next page starts, or an empty string after the last one
   */
  record Page(List<String> prefixes, List<Entry> entries, String next) {
  }

  private record Request(String method, String bucket, String key, Map<String, String> query,
                         Map<String, String> headers, byte[] body, String subject) {
  }

  private final HttpClient http;
  private final String endpointText;
  /**
   * Null for Amazon S3.
   */
  private final URI endpoint;
  private final boolean pathStyle;
  private final Credentials credentials;
  private final String region;
  /**
   * The regions of the buckets that are not in the usual one, learned from the answers.
   */
  private final ConcurrentMap<String, String> regions;
  private final Clock clock;
  private volatile boolean closed;

  /**
   * @param endpoint an empty string for Amazon S3
   * @param regions  shared by the clients of the same account
   */
  S3Client(String endpoint, boolean pathStyle, Credentials credentials, String region,
           ConcurrentMap<String, String> regions, Clock clock) {
    this.endpointText = endpoint;
    this.endpoint = endpoint.isEmpty() ? null : URI.create(endpoint.replaceAll("/+$", ""));
    this.pathStyle = pathStyle;
    this.credentials = credentials;
    this.region = region;
    this.regions = regions;
    this.clock = clock;
    http = HttpClient.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT)
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }

  // --- Buckets ---

  List<Bucket> listBuckets() throws IOException {
    var root = Xml.parse(call(new Request("GET", "", "", Map.of(), Map.of(), null, "/")).body());
    var buckets = new ArrayList<Bucket>();
    for (var list : Xml.children(root, "Buckets")) {
      for (var bucket : Xml.children(list, "Bucket")) {
        buckets.add(new Bucket(Xml.text(bucket, "Name"), time(Xml.text(bucket, "CreationDate"))));
      }
    }
    return buckets;
  }

  /**
   * Whether a bucket exists. One that the account cannot see counts as existing.
   */
  boolean bucketExists(String bucket) throws IOException {
    try {
      call(new Request("HEAD", bucket, "", Map.of(), Map.of(), null, bucket));
      return true;
    } catch (S3Exception e) {
      if (e.status() == 404) {
        return false;
      }
      if (e.status() == 403) {
        return true;
      }
      throw e;
    }
  }

  void createBucket(String bucket) throws IOException {
    byte[] body = null;
    // Amazon S3 wants the region, unless it is the first one; other services accept it.
    if (!region.equals(Account.DEFAULT_REGION)) {
      body = ("<CreateBucketConfiguration xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\">"
          + "<LocationConstraint>" + Xml.escape(region) + "</LocationConstraint></CreateBucketConfiguration>")
          .getBytes(StandardCharsets.UTF_8);
    }
    call(new Request("PUT", bucket, "", Map.of(), Map.of(), body, bucket));
  }

  void deleteBucket(String bucket) throws IOException {
    call(new Request("DELETE", bucket, "", Map.of(), Map.of(), null, bucket));
  }

  // --- Objects ---

  /**
   * One page of the objects whose key starts with a prefix.
   *
   * @param delimiter "/" to have the folders apart, or an empty string for every object inside them
   * @param next      where to start, or an empty string for the first page
   */
  Page list(String bucket, String prefix, String delimiter, String next, int max) throws IOException {
    var query = new LinkedHashMap<String, String>();
    query.put("list-type", "2");
    // Keys can hold characters that XML does not allow.
    query.put("encoding-type", "url");
    query.put("prefix", prefix);
    if (!delimiter.isEmpty()) {
      query.put("delimiter", delimiter);
    }
    if (!next.isEmpty()) {
      query.put("continuation-token", next);
    }
    if (max > 0) {
      query.put("max-keys", Integer.toString(max));
    }
    var root = Xml.parse(call(new Request("GET", bucket, "", query, Map.of(), null, "/" + bucket + "/" + prefix))
        .body());
    boolean encoded = Xml.text(root, "EncodingType").equals("url");
    var prefixes = new ArrayList<String>();
    for (var common : Xml.children(root, "CommonPrefixes")) {
      prefixes.add(decode(Xml.text(common, "Prefix"), encoded));
    }
    var entries = new ArrayList<Entry>();
    for (var content : Xml.children(root, "Contents")) {
      entries.add(new Entry(decode(Xml.text(content, "Key"), encoded), parseSize(Xml.text(content, "Size")),
          time(Xml.text(content, "LastModified"))));
    }
    var truncated = Xml.text(root, "IsTruncated").equals("true");
    return new Page(prefixes, entries, truncated ? Xml.text(root, "NextContinuationToken") : "");
  }

  /**
   * Describes an object, or returns empty if there is none.
   */
  Optional<Entry> head(String bucket, String key) throws IOException {
    try {
      var answer = call(new Request("HEAD", bucket, key, Map.of(), Map.of(), null, "/" + bucket + "/" + key));
      var size = answer.headers().firstValueAsLong("content-length").orElse(0);
      var modified = answer.headers().firstValue("last-modified").map(S3Client::httpTime).orElse(Instant.EPOCH);
      return Optional.of(new Entry(key, size, modified));
    } catch (S3Exception e) {
      if (e.status() == 404) {
        return Optional.empty();
      }
      throw e;
    }
  }

  /**
   * Reads an object from a position.
   */
  InputStream get(String bucket, String key, long offset) throws IOException {
    var headers = offset > 0 ? Map.of("range", "bytes=" + offset + "-") : Map.<String, String>of();
    return send(new Request("GET", bucket, key, Map.of(), headers, null, "/" + bucket + "/" + key),
        HttpResponse.BodyHandlers.ofInputStream(), true).body();
  }

  void put(String bucket, String key, byte[] body) throws IOException {
    call(new Request("PUT", bucket, key, Map.of(), Map.of(), body, "/" + bucket + "/" + key));
  }

  /**
   * Copies an object in one request, inside the service: up to 5 GiB.
   */
  void copy(String fromBucket, String fromKey, String bucket, String key) throws IOException {
    var answer = call(new Request("PUT", bucket, key, Map.of(),
        Map.of("x-amz-copy-source", copySource(fromBucket, fromKey)), null, "/" + fromBucket + "/" + fromKey));
    // The answer of a copy can be an error even when its status is not.
    checkBody(answer.body(), "/" + fromBucket + "/" + fromKey);
  }

  void delete(String bucket, String key) throws IOException {
    call(new Request("DELETE", bucket, key, Map.of(), Map.of(), null, "/" + bucket + "/" + key));
  }

  /**
   * Deletes up to {@link #DELETE_BATCH} objects in one request.
   */
  void delete(String bucket, List<String> keys) throws IOException {
    if (keys.isEmpty()) {
      return;
    }
    var xml = new StringBuilder("<Delete xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\"><Quiet>true</Quiet>");
    for (var key : keys) {
      xml.append("<Object><Key>").append(Xml.escape(key)).append("</Key></Object>");
    }
    var body = xml.append("</Delete>").toString().getBytes(StandardCharsets.UTF_8);
    // S3 refuses this request without a checksum of the body.
    var answer = call(new Request("POST", bucket, "", Map.of("delete", ""), Map.of("content-md5", md5(body),
        "content-type", "application/xml"), body, "/" + bucket));
    var errors = Xml.children(Xml.parse(answer.body()), "Error");
    if (!errors.isEmpty()) {
      var error = errors.getFirst();
      throw new S3Exception(answer.statusCode(), Xml.text(error, "Code"), Xml.text(error, "Message"),
          "/" + bucket + "/" + Xml.text(error, "Key"));
    }
  }

  // --- Access ---

  /**
   * The access control list of an object, or of the bucket itself with an empty key.
   */
  Acl acl(String bucket, String key) throws IOException {
    var answer = call(new Request("GET", bucket, key, Map.of("acl", ""), Map.of(), null, "/" + bucket + "/" + key));
    return Acl.parse(Xml.parse(answer.body()));
  }

  void setAcl(String bucket, String key, Acl acl) throws IOException {
    var body = acl.xml().getBytes(StandardCharsets.UTF_8);
    call(new Request("PUT", bucket, key, Map.of("acl", ""), Map.of("content-md5", md5(body),
        "content-type", "application/xml"), body, "/" + bucket + "/" + key));
  }

  /**
   * Whether the access control lists of a bucket are used. Since 2023 a new bucket of Amazon S3 has
   * them off: its policy alone decides, and changing a list is refused. Where this cannot be asked,
   * as with other services, they count as used.
   */
  boolean usesAcls(String bucket) throws IOException {
    try {
      var root = Xml.parse(call(new Request("GET", bucket, "", Map.of("ownershipControls", ""), Map.of(), null,
          bucket)).body());
      for (var rule : Xml.children(root, "Rule")) {
        if (Xml.text(rule, "ObjectOwnership").equals("BucketOwnerEnforced")) {
          return false;
        }
      }
      return true;
    } catch (S3Exception e) {
      return true;
    }
  }

  // --- Uploads in parts ---

  String startUpload(String bucket, String key) throws IOException {
    var answer = call(new Request("POST", bucket, key, Map.of("uploads", ""), Map.of(), null,
        "/" + bucket + "/" + key));
    return Xml.text(Xml.parse(answer.body()), "UploadId");
  }

  /**
   * Returns the tag of the part, which completing the upload needs.
   */
  String uploadPart(String bucket, String key, String upload, int number, byte[] body) throws IOException {
    var answer = call(new Request("PUT", bucket, key, Map.of("partNumber", Integer.toString(number),
        "uploadId", upload), Map.of(), body, "/" + bucket + "/" + key));
    return answer.headers().firstValue("etag").orElseThrow(() -> new IOException(tr("error.answer")));
  }

  /**
   * Copies a part of an object as a part of an upload, inside the service.
   *
   * @param last position of the last byte, included
   */
  String copyPart(String fromBucket, String fromKey, long first, long last, String bucket, String key,
                  String upload, int number) throws IOException {
    var answer = call(new Request("PUT", bucket, key, Map.of("partNumber", Integer.toString(number),
        "uploadId", upload), Map.of("x-amz-copy-source", copySource(fromBucket, fromKey),
        "x-amz-copy-source-range", "bytes=" + first + "-" + last), null, "/" + fromBucket + "/" + fromKey));
    checkBody(answer.body(), "/" + fromBucket + "/" + fromKey);
    return Xml.text(Xml.parse(answer.body()), "ETag");
  }

  void completeUpload(String bucket, String key, String upload, List<String> tags) throws IOException {
    var xml = new StringBuilder("<CompleteMultipartUpload xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\">");
    for (int i = 0; i < tags.size(); i++) {
      xml.append("<Part><PartNumber>").append(i + 1).append("</PartNumber><ETag>")
          .append(Xml.escape(tags.get(i))).append("</ETag></Part>");
    }
    var body = xml.append("</CompleteMultipartUpload>").toString().getBytes(StandardCharsets.UTF_8);
    var answer = call(new Request("POST", bucket, key, Map.of("uploadId", upload),
        Map.of("content-type", "application/xml"), body, "/" + bucket + "/" + key));
    // Like a copy, completing can fail after the status was sent.
    checkBody(answer.body(), "/" + bucket + "/" + key);
  }

  /**
   * An upload in parts that was neither completed nor aborted.
   */
  record OpenUpload(String key, String id, Instant started) {
  }

  /**
   * The uploads in parts of a key that are still open.
   */
  List<OpenUpload> openUploads(String bucket, String key) throws IOException {
    var root = Xml.parse(call(new Request("GET", bucket, "", Map.of("uploads", "", "prefix", key), Map.of(), null,
        "/" + bucket + "/" + key)).body());
    var found = new ArrayList<OpenUpload>();
    for (var upload : Xml.children(root, "Upload")) {
      if (Xml.text(upload, "Key").equals(key)) {
        found.add(new OpenUpload(key, Xml.text(upload, "UploadId"), time(Xml.text(upload, "Initiated"))));
      }
    }
    return found;
  }

  void abortUpload(String bucket, String key, String upload) throws IOException {
    call(new Request("DELETE", bucket, key, Map.of("uploadId", upload), Map.of(), null, "/" + bucket + "/" + key));
  }

  /**
   * The longest a link can last: a limit of the signatures of AWS.
   */
  static final java.time.Duration LONGEST_LINK = java.time.Duration.ofDays(7);

  /**
   * A link to download an object without signing in, until it expires. Asking for the object first
   * makes sure it exists, and teaches the region of its bucket, which the link must name.
   */
  String link(String bucket, String key, java.time.Duration valid) throws IOException {
    if (valid.isNegative() || valid.isZero() || valid.compareTo(LONGEST_LINK) > 0) {
      throw new IllegalArgumentException("A link lasts from a second to seven days: " + valid);
    }
    if (head(bucket, key).isEmpty()) {
      throw new S3Exception(404, "NoSuchKey", "", "/" + bucket + "/" + key);
    }
    var bare = address(bucket, key, Map.of());
    var query = Signer.presign(bare.getRawPath(), Map.of(), bare.getRawAuthority(), credentials,
        regions.getOrDefault(bucket, region), clock.instant(), valid);
    return bare + "?" + Signer.query(query);
  }

  boolean isOpen() {
    return !closed;
  }

  /**
   * A new client like this one, for example to clean up after this one was closed to cancel something.
   */
  S3Client reopened() {
    return new S3Client(endpointText, pathStyle, credentials, region, regions, clock);
  }

  /**
   * Stops the requests that are waiting, without waiting for them.
   */
  @Override
  public void close() {
    closed = true;
    http.shutdownNow();
  }

  // --- Requests ---

  private HttpResponse<byte[]> call(Request request) throws IOException {
    return send(request, HttpResponse.BodyHandlers.ofByteArray(), true);
  }

  /**
   * Sends a request, and once more if the answer names the region of the bucket.
   */
  private <T> HttpResponse<T> send(Request request, HttpResponse.BodyHandler<T> handler, boolean retry)
      throws IOException {
    if (closed) {
      throw new IOException(tr("error.closed"));
    }
    var bucketRegion = request.bucket().isEmpty() ? region : regions.getOrDefault(request.bucket(), region);
    var address = address(request.bucket(), request.key(), request.query());
    var body = request.body() == null ? new byte[0] : request.body();
    var hash = request.body() == null ? Signer.EMPTY_HASH : Signer.sha256(body, 0, body.length);
    var now = clock.instant();
    var signed = new LinkedHashMap<String, String>(request.headers());
    signed.put("host", address.getRawAuthority());
    signed.put("x-amz-date", Signer.time(now));
    signed.put("x-amz-content-sha256", hash);
    if (!credentials.sessionToken().isEmpty()) {
      signed.put("x-amz-security-token", credentials.sessionToken());
    }
    var builder = HttpRequest.newBuilder(address)
        .method(request.method(), request.body() == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofByteArray(body))
        .header("Authorization", Signer.authorization(request.method(), address.getRawPath(), request.query(),
            signed, hash, credentials, bucketRegion, "s3", now));
    signed.forEach((name, value) -> {
      if (!name.equals("host")) {
        builder.header(name, value);
      }
    });
    HttpResponse<T> answer;
    try {
      answer = http.send(builder.build(), handler);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new InterruptedIOException(tr("error.closed"));
    } catch (IOException e) {
      if (closed) {
        throw new IOException(tr("error.closed"), e);
      }
      var reason = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
      throw new IOException(tr("error.network", address.getHost(), reason), e);
    }
    if (answer.statusCode() < 300) {
      return answer;
    }
    var error = error(answer);
    var named = answer.headers().firstValue("x-amz-bucket-region").orElse(error.region());
    if (retry && !request.bucket().isEmpty() && !named.isEmpty() && !named.equals(bucketRegion)
        && (answer.statusCode() == 301 || answer.statusCode() == 400 || WRONG_REGION.contains(error.code()))) {
      regions.put(request.bucket(), named);
      return send(request, handler, false);
    }
    throw new S3Exception(answer.statusCode(), error.code(), error.message(), request.subject());
  }

  private record Error(String code, String message, String region) {
  }

  private static Error error(HttpResponse<?> answer) throws IOException {
    byte[] bytes = switch (answer.body()) {
      case byte[] read -> read;
      case InputStream stream -> {
        try (stream) {
          yield stream.readNBytes(64 * 1024);
        }
      }
      case null, default -> new byte[0];
    };
    if (bytes.length == 0) {
      return new Error("", "", "");
    }
    try {
      var root = Xml.parse(bytes);
      return new Error(Xml.text(root, "Code"), Xml.text(root, "Message"), Xml.text(root, "Region"));
    } catch (IOException _) {
      return new Error("", "", "");
    }
  }

  private static void checkBody(byte[] body, String subject) throws IOException {
    if (body.length == 0) {
      return;
    }
    Element root = Xml.parse(body);
    if (root.getTagName().equals("Error")) {
      throw new S3Exception(200, Xml.text(root, "Code"), Xml.text(root, "Message"), subject);
    }
  }

  /**
   * The address of a request: the bucket goes in the name of the host, unless it cannot.
   */
  URI address(String bucket, String key, Map<String, String> query) {
    var bucketRegion = bucket.isEmpty() ? region : regions.getOrDefault(bucket, region);
    String scheme;
    String host;
    String base;
    // A dot in the name of the bucket would not match the certificate of the service.
    boolean virtual = !pathStyle && !bucket.isEmpty() && !bucket.contains(".");
    if (endpoint == null) {
      scheme = "https";
      host = (virtual ? bucket + "." : "") + "s3." + bucketRegion + ".amazonaws.com";
      base = "";
    } else {
      scheme = endpoint.getScheme();
      host = (virtual ? bucket + "." : "") + endpoint.getHost() + (endpoint.getPort() < 0 ? "" : ":" + endpoint.getPort());
      base = endpoint.getRawPath() == null ? "" : endpoint.getRawPath();
    }
    var path = bucket.isEmpty() ? "/" : virtual ? "/" + key : "/" + bucket + (key.isEmpty() ? "" : "/" + key);
    var text = scheme + "://" + host + base + Signer.encodePath(path);
    var encodedQuery = Signer.query(query);
    return URI.create(encodedQuery.isEmpty() ? text : text + "?" + encodedQuery);
  }

  private static String copySource(String bucket, String key) {
    return Signer.encodePath("/" + bucket + "/" + key);
  }

  private static String decode(String text, boolean encoded) {
    return encoded ? URLDecoder.decode(text, StandardCharsets.UTF_8) : text;
  }

  private static long parseSize(String text) {
    try {
      return Long.parseLong(text);
    } catch (NumberFormatException _) {
      return 0;
    }
  }

  private static Instant time(String text) {
    try {
      return Instant.parse(text);
    } catch (RuntimeException _) {
      return Instant.EPOCH;
    }
  }

  private static Instant httpTime(String text) {
    try {
      return java.time.ZonedDateTime.parse(text, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
    } catch (RuntimeException _) {
      return Instant.EPOCH;
    }
  }

  private static String md5(byte[] body) {
    try {
      return Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(body));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
