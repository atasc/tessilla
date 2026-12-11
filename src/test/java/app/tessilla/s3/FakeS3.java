package app.tessilla.s3;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

/**
 * A small S3 on this computer, with the bucket in the path. It checks the signature of every request,
 * as S3 does, so a request signed differently from how it is sent fails. Thread-safe.
 */
final class FakeS3 implements AutoCloseable {

  static final String ACCESS_KEY = "AKIAFAKE";
  static final String SECRET_KEY = "segreto/di+prova";
  static final String REGION = "eu-south-1";

  private static final Pattern AUTHORIZATION = Pattern.compile(
      "AWS4-HMAC-SHA256 Credential=([^/]+)/(\\d{8})/([^/]+)/s3/aws4_request,SignedHeaders=([^,]+),Signature=(\\w+)");

  record Stored(byte[] bytes, Instant modified) {
  }

  private record Part(byte[] bytes, String tag) {
  }

  private record Upload(String bucket, String key, Instant started) {
  }

  private final HttpServer server;
  private final Map<String, TreeMap<String, Stored>> buckets = new ConcurrentHashMap<>();
  /**
   * Buckets in a region other than {@link #REGION}.
   */
  private final Map<String, String> regions = new ConcurrentHashMap<>();
  private final Map<String, TreeMap<Integer, Part>> uploads = new ConcurrentHashMap<>();
  private final Map<String, Upload> uploadKeys = new ConcurrentHashMap<>();
  /**
   * Runs before each request is answered, with its operation.
   */
  volatile java.util.function.Consumer<String> beforeAnswer = _ -> {
  };
  /**
   * "METHOD operation" of every request, in order.
   */
  final List<String> requests = new CopyOnWriteArrayList<>();
  volatile int pageSize = 1000;
  private volatile int uploadCount;

  FakeS3() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", exchange -> {
      try (exchange) {
        handle(exchange);
      } catch (RuntimeException | IOException e) {
        e.printStackTrace();
        throw e;
      }
    });
    server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
    server.start();
  }

  String endpoint() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  synchronized void bucket(String name) {
    buckets.computeIfAbsent(name, _ -> new TreeMap<>());
  }

  synchronized void bucket(String name, String region) {
    bucket(name);
    regions.put(name, region);
  }

  synchronized void put(String bucket, String key, String text) {
    buckets.get(bucket).put(key, new Stored(text.getBytes(StandardCharsets.UTF_8), Instant.now()));
  }

  synchronized void put(String bucket, String key, byte[] bytes) {
    buckets.get(bucket).put(key, new Stored(bytes, Instant.now()));
  }

  synchronized Optional<byte[]> get(String bucket, String key) {
    var objects = buckets.get(bucket);
    return objects == null ? Optional.empty() : Optional.ofNullable(objects.get(key)).map(Stored::bytes);
  }

  synchronized Set<String> keys(String bucket) {
    var objects = buckets.get(bucket);
    return objects == null ? Set.of() : Set.copyOf(objects.keySet());
  }

  synchronized boolean hasBucket(String bucket) {
    return buckets.containsKey(bucket);
  }

  /**
   * Uploads in parts that were neither completed nor aborted.
   */
  int openUploads() {
    return uploads.size();
  }

  @Override
  public void close() {
    server.stop(0);
  }

  // --- Requests ---

  private void handle(HttpExchange exchange) throws IOException {
    var method = exchange.getRequestMethod();
    var rawPath = exchange.getRequestURI().getRawPath();
    var query = query(exchange.getRequestURI().getRawQuery());
    var body = exchange.getRequestBody().readAllBytes();
    var path = URLDecoder.decode(rawPath.replace("+", "%2B"), StandardCharsets.UTF_8);
    var trimmed = path.substring(1);
    int slash = trimmed.indexOf('/');
    var bucket = slash < 0 ? trimmed : trimmed.substring(0, slash);
    var key = slash < 0 ? "" : trimmed.substring(slash + 1);
    var operation = method + " " + (bucket.isEmpty() ? "buckets" : key.isEmpty() ? "bucket" : "object")
        + (query.isEmpty() ? "" : " " + String.join(",", new TreeSet<>(query.keySet())));
    requests.add(operation);

    beforeAnswer.accept(operation);
    var problem = checkSignature(exchange, method, rawPath, query, body, bucket);
    if (problem != null) {
      problem.send(exchange, method);
      return;
    }
    synchronized (this) {
      if (!bucket.isEmpty() && (query.containsKey("acl") || query.containsKey("ownershipControls"))) {
        accessRequest(exchange, method, bucket, key, query, body);
      } else if (bucket.isEmpty()) {
        listBuckets(exchange);
      } else if (key.isEmpty()) {
        bucketRequest(exchange, method, bucket, query, body);
      } else {
        objectRequest(exchange, method, bucket, key, query, body);
      }
    }
  }

  static final String OWNER_ID = "79a59df900b949e55d96a1e698fbacedfd6e09d98eacf8f8d5218e7cd47ef2be";
  /**
   * The access control lists that were set, by bucket and key; the others are private to the owner.
   */
  final Map<String, String> acls = new ConcurrentHashMap<>();
  /**
   * The buckets whose lists are off, as in the new buckets of Amazon S3.
   */
  final Set<String> aclsOff = ConcurrentHashMap.newKeySet();
  /**
   * The buckets that refuse to be made public.
   */
  final Set<String> blockPublic = ConcurrentHashMap.newKeySet();

  /**
   * The list of an object, or of a bucket with an empty key.
   */
  String acl(String bucket, String key) {
    return acls.getOrDefault(bucket + "/" + key, "<AccessControlPolicy><Owner><ID>" + OWNER_ID
        + "</ID><DisplayName>anna</DisplayName></Owner><AccessControlList><Grant><Grantee "
        + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:type=\"CanonicalUser\"><ID>" + OWNER_ID
        + "</ID><DisplayName>anna</DisplayName></Grantee><Permission>FULL_CONTROL</Permission></Grant>"
        + "</AccessControlList></AccessControlPolicy>");
  }

  private void accessRequest(HttpExchange exchange, String method, String bucket, String key,
                             Map<String, String> query, byte[] body) throws IOException {
    var objects = buckets.get(bucket);
    if (objects == null) {
      error(exchange, method, 404, "NoSuchBucket");
      return;
    }
    if (query.containsKey("ownershipControls")) {
      if (aclsOff.contains(bucket)) {
        reply(exchange, method, 200, "<OwnershipControls><Rule><ObjectOwnership>BucketOwnerEnforced"
            + "</ObjectOwnership></Rule></OwnershipControls>");
      } else {
        error(exchange, method, 404, "OwnershipControlsNotFoundError");
      }
      return;
    }
    if (!key.isEmpty() && !objects.containsKey(key)) {
      error(exchange, method, 404, "NoSuchKey");
      return;
    }
    switch (method) {
      case "GET" -> reply(exchange, method, 200, acl(bucket, key));
      case "PUT" -> {
        var text = new String(body, StandardCharsets.UTF_8);
        if (aclsOff.contains(bucket)) {
          error(exchange, method, 400, "AccessControlListNotSupported");
        } else if (!Base64.getEncoder().encodeToString(HexFormat.of().parseHex(md5(body)))
            .equals(exchange.getRequestHeaders().getFirst("content-md5"))) {
          error(exchange, method, 400, "InvalidDigest");
        } else if (!text.contains("<Owner><ID>" + OWNER_ID + "</ID></Owner>")) {
          error(exchange, method, 400, "MalformedACLError");
        } else if (blockPublic.contains(bucket) && text.contains("AllUsers")) {
          error(exchange, method, 403, "AccessDenied");
        } else {
          acls.put(bucket + "/" + key, text);
          reply(exchange, method, 200, "");
        }
      }
      default -> error(exchange, method, 405, "MethodNotAllowed");
    }
  }

  private record Problem(int status, String code, Map<String, String> headers) {

    void send(HttpExchange exchange, String method) throws IOException {
      headers.forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
      reply(exchange, method, status, "<Error><Code>" + code + "</Code><Message>" + code + "</Message></Error>");
    }
  }

  private Problem checkSignature(HttpExchange exchange, String method, String rawPath, Map<String, String> query,
                                 byte[] body, String bucket) {
    if (query.containsKey("X-Amz-Signature")) {
      return checkLink(exchange, method, rawPath, query);
    }
    var authorization = exchange.getRequestHeaders().getFirst("Authorization");
    var matcher = authorization == null ? null : AUTHORIZATION.matcher(authorization);
    if (matcher == null || !matcher.matches()) {
      return new Problem(403, "AccessDenied", Map.of());
    }
    if (!matcher.group(1).equals(ACCESS_KEY)) {
      return new Problem(403, "InvalidAccessKeyId", Map.of());
    }
    var region = matcher.group(3);
    var expected = regions.getOrDefault(bucket, REGION);
    if (!bucket.isEmpty() && buckets.containsKey(bucket) && !region.equals(expected)) {
      return new Problem(301, "PermanentRedirect", Map.of("x-amz-bucket-region", expected));
    }
    var hash = exchange.getRequestHeaders().getFirst("x-amz-content-sha256");
    if (hash == null || !hash.equals(Signer.sha256(body, 0, body.length))) {
      return new Problem(400, "XAmzContentSHA256Mismatch", Map.of());
    }
    var headers = new LinkedHashMap<String, String>();
    for (var name : matcher.group(4).split(";")) {
      var value = exchange.getRequestHeaders().getFirst(name);
      if (value == null) {
        return new Problem(403, "SignatureDoesNotMatch", Map.of());
      }
      headers.put(name, value);
    }
    var time = Instant.from(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
        .parse(exchange.getRequestHeaders().getFirst("x-amz-date")));
    var again = Signer.authorization(method, rawPath, query, headers, hash,
        new Credentials(ACCESS_KEY, SECRET_KEY, ""), region, "s3", time);
    return again.equals(authorization) ? null : new Problem(403, "SignatureDoesNotMatch", Map.of());
  }

  /**
   * A link: the signature is in the query, and only the host is signed.
   */
  private Problem checkLink(HttpExchange exchange, String method, String rawPath, Map<String, String> query) {
    var credential = query.getOrDefault("X-Amz-Credential", "").split("/");
    if (!method.equals("GET") || credential.length != 5 || !credential[0].equals(ACCESS_KEY)) {
      return new Problem(403, "AccessDenied", Map.of());
    }
    var time = Instant.from(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
        .parse(query.get("X-Amz-Date")));
    var valid = java.time.Duration.ofSeconds(Long.parseLong(query.get("X-Amz-Expires")));
    if (Instant.now().isAfter(time.plus(valid))) {
      return new Problem(403, "AccessDenied", Map.of());
    }
    var rest = new java.util.HashMap<>(query);
    for (var name : List.of("X-Amz-Algorithm", "X-Amz-Credential", "X-Amz-Date", "X-Amz-Expires",
        "X-Amz-SignedHeaders", "X-Amz-Signature")) {
      rest.remove(name);
    }
    var again = Signer.presign(rawPath, rest, exchange.getRequestHeaders().getFirst("Host"),
        new Credentials(ACCESS_KEY, SECRET_KEY, ""), credential[2], time, valid);
    return again.get("X-Amz-Signature").equals(query.get("X-Amz-Signature")) ? null
        : new Problem(403, "SignatureDoesNotMatch", Map.of());
  }

  private void listBuckets(HttpExchange exchange) throws IOException {
    var xml = new StringBuilder("<ListAllMyBucketsResult><Buckets>");
    for (var name : new TreeSet<>(buckets.keySet())) {
      xml.append("<Bucket><Name>").append(name).append("</Name><CreationDate>2024-01-02T03:04:05.000Z")
          .append("</CreationDate></Bucket>");
    }
    reply(exchange, "GET", 200, xml.append("</Buckets></ListAllMyBucketsResult>").toString());
  }

  private void bucketRequest(HttpExchange exchange, String method, String bucket, Map<String, String> query,
                             byte[] body) throws IOException {
    var objects = buckets.get(bucket);
    if (method.equals("PUT")) {
      if (objects != null) {
        error(exchange, method, 409, "BucketAlreadyOwnedByYou");
        return;
      }
      var text = new String(body, StandardCharsets.UTF_8);
      buckets.put(bucket, new TreeMap<>());
      if (text.contains("<LocationConstraint>")) {
        regions.put(bucket, text.replaceAll(".*<LocationConstraint>(.*)</LocationConstraint>.*", "$1"));
      }
      reply(exchange, method, 200, "");
      return;
    }
    if (objects == null) {
      error(exchange, method, 404, "NoSuchBucket");
      return;
    }
    switch (method) {
      case "HEAD" -> reply(exchange, method, 200, "");
      case "DELETE" -> {
        if (!objects.isEmpty()) {
          error(exchange, method, 409, "BucketNotEmpty");
          return;
        }
        buckets.remove(bucket);
        reply(exchange, method, 204, "");
      }
      case "GET" -> {
        if (query.containsKey("uploads")) {
          var xml = new StringBuilder("<ListMultipartUploadsResult>");
          uploadKeys.forEach((id, upload) -> {
            if (upload.bucket().equals(bucket) && upload.key().startsWith(query.getOrDefault("prefix", ""))) {
              xml.append("<Upload><Key>").append(escape(upload.key())).append("</Key><UploadId>").append(id)
                  .append("</UploadId><Initiated>").append(upload.started()).append("</Initiated></Upload>");
            }
          });
          reply(exchange, method, 200, xml.append("</ListMultipartUploadsResult>").toString());
        } else {
          list(exchange, objects, query);
        }
      }
      case "POST" -> {
        if (!query.containsKey("delete") || exchange.getRequestHeaders().getFirst("content-md5") == null) {
          error(exchange, method, 400, "InvalidRequest");
          return;
        }
        var matcher = Pattern.compile("<Key>(.*?)</Key>").matcher(new String(body, StandardCharsets.UTF_8));
        while (matcher.find()) {
          objects.remove(unescape(matcher.group(1)));
        }
        reply(exchange, method, 200, "<DeleteResult></DeleteResult>");
      }
      default -> error(exchange, method, 405, "MethodNotAllowed");
    }
  }

  private void list(HttpExchange exchange, TreeMap<String, Stored> objects, Map<String, String> query)
      throws IOException {
    var prefix = query.getOrDefault("prefix", "");
    var delimiter = query.getOrDefault("delimiter", "");
    int max = Math.min(pageSize, Integer.parseInt(query.getOrDefault("max-keys", "1000")));
    var after = query.getOrDefault("continuation-token", "");
    boolean encode = "url".equals(query.get("encoding-type"));
    // Every item in order, a folder once.
    var items = new TreeMap<String, Stored>();
    for (var entry : objects.tailMap(prefix).entrySet()) {
      if (!entry.getKey().startsWith(prefix)) {
        break;
      }
      var rest = entry.getKey().substring(prefix.length());
      int cut = delimiter.isEmpty() ? -1 : rest.indexOf(delimiter);
      items.put(cut < 0 ? entry.getKey() : prefix + rest.substring(0, cut + 1), cut < 0 ? entry.getValue() : null);
    }
    var xml = new StringBuilder("<ListBucketResult>");
    if (encode) {
      xml.append("<EncodingType>url</EncodingType>");
    }
    int count = 0;
    String last = null;
    boolean truncated = false;
    for (var item : items.entrySet()) {
      if (!after.isEmpty() && item.getKey().compareTo(after) <= 0) {
        continue;
      }
      if (count == max) {
        truncated = true;
        break;
      }
      var name = encode ? URLEncoder.encode(item.getKey(), StandardCharsets.UTF_8) : item.getKey();
      if (item.getValue() == null) {
        xml.append("<CommonPrefixes><Prefix>").append(name).append("</Prefix></CommonPrefixes>");
      } else {
        xml.append("<Contents><Key>").append(name).append("</Key><Size>").append(item.getValue().bytes().length)
            .append("</Size><LastModified>").append(item.getValue().modified()).append("</LastModified></Contents>");
      }
      last = item.getKey();
      count++;
    }
    xml.append("<IsTruncated>").append(truncated).append("</IsTruncated>");
    if (truncated) {
      xml.append("<NextContinuationToken>").append(escape(last)).append("</NextContinuationToken>");
    }
    reply(exchange, "GET", 200, xml.append("</ListBucketResult>").toString());
  }

  private void objectRequest(HttpExchange exchange, String method, String bucket, String key,
                             Map<String, String> query, byte[] body) throws IOException {
    var objects = buckets.get(bucket);
    if (objects == null) {
      error(exchange, method, 404, "NoSuchBucket");
      return;
    }
    var copySource = exchange.getRequestHeaders().getFirst("x-amz-copy-source");
    var uploadId = query.get("uploadId");
    switch (method) {
      case "HEAD", "GET" -> {
        var stored = objects.get(key);
        if (stored == null) {
          error(exchange, method, 404, "NoSuchKey");
          return;
        }
        var bytes = stored.bytes();
        var range = exchange.getRequestHeaders().getFirst("range");
        int status = 200;
        if (range != null) {
          int start = Integer.parseInt(range.replaceAll("bytes=(\\d+)-.*", "$1"));
          if (start >= bytes.length) {
            error(exchange, method, 416, "InvalidRange");
            return;
          }
          bytes = Arrays.copyOfRange(bytes, start, bytes.length);
          status = 206;
        }
        exchange.getResponseHeaders().add("Last-Modified", DateTimeFormatter.RFC_1123_DATE_TIME
            .format(ZonedDateTime.ofInstant(stored.modified(), ZoneOffset.UTC)));
        if (method.equals("HEAD")) {
          exchange.getResponseHeaders().add("Content-Length", Integer.toString(bytes.length));
          exchange.sendResponseHeaders(status, -1);
        } else {
          exchange.sendResponseHeaders(status, bytes.length);
          exchange.getResponseBody().write(bytes);
        }
      }
      case "PUT" -> {
        byte[] contents = body;
        if (copySource != null) {
          var source = URLDecoder.decode(copySource.replace("+", "%2B"), StandardCharsets.UTF_8).substring(1);
          var from = buckets.getOrDefault(source.substring(0, source.indexOf('/')), new TreeMap<>())
              .get(source.substring(source.indexOf('/') + 1));
          if (from == null) {
            error(exchange, method, 404, "NoSuchKey");
            return;
          }
          contents = from.bytes();
          var range = exchange.getRequestHeaders().getFirst("x-amz-copy-source-range");
          if (range != null) {
            var bounds = range.substring("bytes=".length()).split("-");
            contents = Arrays.copyOfRange(contents, Integer.parseInt(bounds[0]), Integer.parseInt(bounds[1]) + 1);
          }
        }
        if (uploadId != null) {
          var parts = uploads.get(uploadId);
          if (parts == null) {
            error(exchange, method, 404, "NoSuchUpload");
            return;
          }
          var tag = "\"" + md5(contents) + "\"";
          parts.put(Integer.parseInt(query.get("partNumber")), new Part(contents, tag));
          exchange.getResponseHeaders().add("ETag", tag);
          reply(exchange, method, 200, copySource == null ? ""
              : "<CopyPartResult><ETag>" + escape(tag) + "</ETag></CopyPartResult>");
          return;
        }
        objects.put(key, new Stored(contents, Instant.now()));
        reply(exchange, method, 200, copySource == null ? "" : "<CopyObjectResult></CopyObjectResult>");
      }
      case "POST" -> {
        if (query.containsKey("uploads")) {
          var id = "upload-" + ++uploadCount;
          uploads.put(id, new TreeMap<>());
          uploadKeys.put(id, new Upload(bucket, key, Instant.now()));
          reply(exchange, method, 200, "<InitiateMultipartUploadResult><UploadId>" + id
              + "</UploadId></InitiateMultipartUploadResult>");
          return;
        }
        var parts = uploadId == null ? null : uploads.remove(uploadId);
        if (uploadId != null) {
          uploadKeys.remove(uploadId);
        }
        if (parts == null) {
          error(exchange, method, 404, "NoSuchUpload");
          return;
        }
        var all = new ByteArrayOutputStream();
        var matcher = Pattern.compile("<PartNumber>(\\d+)</PartNumber><ETag>(.*?)</ETag>")
            .matcher(new String(body, StandardCharsets.UTF_8));
        int expected = 1;
        while (matcher.find()) {
          var part = parts.get(Integer.parseInt(matcher.group(1)));
          if (part == null || Integer.parseInt(matcher.group(1)) != expected++
              || !part.tag().equals(unescape(matcher.group(2)))) {
            error(exchange, method, 400, "InvalidPart");
            return;
          }
          all.writeBytes(part.bytes());
        }
        objects.put(key, new Stored(all.toByteArray(), Instant.now()));
        reply(exchange, method, 200, "<CompleteMultipartUploadResult></CompleteMultipartUploadResult>");
      }
      case "DELETE" -> {
        if (uploadId != null) {
          uploads.remove(uploadId);
          uploadKeys.remove(uploadId);
        } else {
          objects.remove(key);
        }
        reply(exchange, method, 204, "");
      }
      default -> error(exchange, method, 405, "MethodNotAllowed");
    }
  }

  // --- Helpers ---

  private static void error(HttpExchange exchange, String method, int status, String code) throws IOException {
    reply(exchange, method, status, "<Error><Code>" + code + "</Code><Message>" + code + "</Message></Error>");
  }

  private static void reply(HttpExchange exchange, String method, int status, String text) throws IOException {
    var bytes = text.getBytes(StandardCharsets.UTF_8);
    if (method.equals("HEAD") || bytes.length == 0) {
      exchange.sendResponseHeaders(status, -1);
      return;
    }
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
  }

  private static Map<String, String> query(String raw) {
    var query = new LinkedHashMap<String, String>();
    if (raw == null || raw.isEmpty()) {
      return query;
    }
    for (var pair : raw.split("&")) {
      int equals = pair.indexOf('=');
      var name = equals < 0 ? pair : pair.substring(0, equals);
      var value = equals < 0 ? "" : pair.substring(equals + 1);
      query.put(URLDecoder.decode(name.replace("+", "%2B"), StandardCharsets.UTF_8),
          URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8));
    }
    return query;
  }

  private static String md5(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String escape(String text) {
    return Xml.escape(text);
  }

  private static String unescape(String text) {
    return text.replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&amp;", "&");
  }
}
