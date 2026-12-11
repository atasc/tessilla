package app.tessilla.s3;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;

/**
 * Signs the requests to S3 with the version 4 of the signatures of AWS.
 */
final class Signer {

  static final String ALGORITHM = "AWS4-HMAC-SHA256";
  /**
   * The hash of an empty body.
   */
  static final String EMPTY_HASH = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

  /**
   * The hash of a body that is not signed, as in the links.
   */
  static final String UNSIGNED_PAYLOAD = "UNSIGNED-PAYLOAD";

  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
      .withZone(ZoneOffset.UTC);
  private static final String UNRESERVED =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.~";

  private Signer() {
  }

  /**
   * The value of the header {@code Authorization}.
   *
   * @param path    the path as it is sent, already encoded
   * @param query   names and values not encoded
   * @param headers every header to sign, with the host; names in any case
   */
  static String authorization(String method, String path, Map<String, String> query, Map<String, String> headers,
                              String payloadHash, Credentials credentials, String region, String service,
                              Instant time) {
    var canonicalHeaders = canonical(headers);
    var signedHeaders = String.join(";", canonicalHeaders.keySet());
    var amzTime = TIME.format(time);
    var scope = scope(amzTime, region, service);
    return ALGORITHM + " Credential=" + credentials.accessKey() + "/" + scope
        + ",SignedHeaders=" + signedHeaders + ",Signature="
        + signature(method, path, query, canonicalHeaders, payloadHash, credentials, region, service, amzTime);
  }

  /**
   * The query of a link that lets anyone read an object until it expires, signature included.
   *
   * @param host the name of the host, with the port if it is not the usual one
   */
  static Map<String, String> presign(String path, Map<String, String> query, String host, Credentials credentials,
                                     String region, Instant time, java.time.Duration valid) {
    var amzTime = TIME.format(time);
    var signed = new TreeMap<>(query);
    signed.put("X-Amz-Algorithm", ALGORITHM);
    signed.put("X-Amz-Credential", credentials.accessKey() + "/" + scope(amzTime, region, "s3"));
    signed.put("X-Amz-Date", amzTime);
    signed.put("X-Amz-Expires", Long.toString(valid.toSeconds()));
    if (!credentials.sessionToken().isEmpty()) {
      signed.put("X-Amz-Security-Token", credentials.sessionToken());
    }
    signed.put("X-Amz-SignedHeaders", "host");
    var signature = signature("GET", path, signed, canonical(Map.of("host", host)), UNSIGNED_PAYLOAD, credentials,
        region, "s3", amzTime);
    signed.put("X-Amz-Signature", signature);
    return signed;
  }

  private static TreeMap<String, String> canonical(Map<String, String> headers) {
    var canonicalHeaders = new TreeMap<String, String>();
    headers.forEach((name, value) -> canonicalHeaders.put(name.toLowerCase(Locale.ROOT),
        value.strip().replaceAll(" +", " ")));
    return canonicalHeaders;
  }

  private static String scope(String amzTime, String region, String service) {
    return amzTime.substring(0, 8) + "/" + region + "/" + service + "/aws4_request";
  }

  private static String signature(String method, String path, Map<String, String> query,
                                  TreeMap<String, String> canonicalHeaders, String payloadHash,
                                  Credentials credentials, String region, String service, String amzTime) {
    var signedHeaders = String.join(";", canonicalHeaders.keySet());
    var request = new StringBuilder()
        .append(method).append('\n')
        .append(path.isEmpty() ? "/" : path).append('\n')
        .append(query(query)).append('\n');
    canonicalHeaders.forEach((name, value) -> request.append(name).append(':').append(value).append('\n'));
    request.append('\n').append(signedHeaders).append('\n').append(payloadHash);

    var day = amzTime.substring(0, 8);
    var scope = scope(amzTime, region, service);
    var toSign = ALGORITHM + "\n" + amzTime + "\n" + scope + "\n" + sha256(request.toString());
    var key = hmac(("AWS4" + credentials.secretKey()).getBytes(StandardCharsets.UTF_8), day);
    key = hmac(key, region);
    key = hmac(key, service);
    key = hmac(key, "aws4_request");
    return HexFormat.of().formatHex(hmac(key, toSign));
  }

  /**
   * The time as the header {@code x-amz-date} wants it.
   */
  static String time(Instant time) {
    return TIME.format(time);
  }

  /**
   * The query as it is signed and sent: sorted, every name and value encoded.
   */
  static String query(Map<String, String> query) {
    var sorted = new TreeMap<String, String>();
    query.forEach((name, value) -> sorted.put(encode(name), encode(value)));
    var joined = new StringJoiner("&");
    sorted.forEach((name, value) -> joined.add(name + "=" + value));
    return joined.toString();
  }

  /**
   * A path of S3 encoded once, keeping the separators: the keys are signed as they are.
   */
  static String encodePath(String path) {
    var parts = new StringJoiner("/");
    for (var part : path.split("/", -1)) {
      parts.add(encode(part));
    }
    return parts.toString();
  }

  /**
   * Encodes everything but the unreserved characters, as the signature wants.
   */
  static String encode(String text) {
    var result = new StringBuilder();
    for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
      char c = (char) (b & 0xff);
      if (c < 128 && UNRESERVED.indexOf(c) >= 0) {
        result.append(c);
      } else {
        result.append('%').append(HexFormat.of().withUpperCase().toHexDigits(b));
      }
    }
    return result.toString();
  }

  static String sha256(String text) {
    var bytes = text.getBytes(StandardCharsets.UTF_8);
    return sha256(bytes, 0, bytes.length);
  }

  static String sha256(byte[] bytes, int offset, int length) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      digest.update(bytes, offset, length);
      return HexFormat.of().formatHex(digest.digest());
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte[] hmac(byte[] key, String text) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
