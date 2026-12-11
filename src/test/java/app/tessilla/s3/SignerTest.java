package app.tessilla.s3;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The examples that AWS publishes, with their signatures.
 */
class SignerTest {

  @Test
  void signsTheExampleOfTheTestSuite() {
    // get-vanilla, from the test suite of the version 4 of the signatures.
    var headers = new LinkedHashMap<String, String>();
    headers.put("Host", "example.amazonaws.com");
    headers.put("X-Amz-Date", "20150830T123600Z");
    var credentials = new Credentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", "");
    assertEquals("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, "
            .replace(", ", ",") + "SignedHeaders=host;x-amz-date,"
            + "Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31",
        Signer.authorization("GET", "/", Map.of(), headers, Signer.EMPTY_HASH, credentials, "us-east-1",
            "service", Instant.parse("2015-08-30T12:36:00Z")));
  }

  @Test
  void signsTheExampleOfS3() {
    // "GET Object", from the documentation of the signatures of S3.
    var headers = new LinkedHashMap<String, String>();
    headers.put("Host", "examplebucket.s3.amazonaws.com");
    headers.put("Range", "bytes=0-9");
    headers.put("x-amz-content-sha256", Signer.EMPTY_HASH);
    headers.put("x-amz-date", "20130524T000000Z");
    var credentials = new Credentials("AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", "");
    assertEquals("AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request,"
            + "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date,"
            + "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41",
        Signer.authorization("GET", "/test.txt", Map.of(), headers, Signer.EMPTY_HASH, credentials, "us-east-1",
            "s3", Instant.parse("2013-05-24T00:00:00Z")));
  }

  @Test
  void signsTheExampleOfALink() {
    // "Example: GET Object" with the signature in the query, from the documentation of S3.
    var credentials = new Credentials("AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", "");
    var query = Signer.presign("/test.txt", Map.of(), "examplebucket.s3.amazonaws.com", credentials, "us-east-1",
        Instant.parse("2013-05-24T00:00:00Z"), java.time.Duration.ofDays(1));
    assertEquals("aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404", query.get("X-Amz-Signature"));
    assertEquals("X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Credential=AKIAIOSFODNN7EXAMPLE%2F20130524%2Fus-east-1"
        + "%2Fs3%2Faws4_request&X-Amz-Date=20130524T000000Z&X-Amz-Expires=86400&X-Amz-Signature="
        + "aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404&X-Amz-SignedHeaders=host",
        Signer.query(query));
  }

  @Test
  void encodesKeysOnceKeepingTheSeparators() {
    assertEquals("/b/una%20cartella/%C3%A8%2Bx~_.-", Signer.encodePath("/b/una cartella/è+x~_.-"));
    assertEquals("/b/a//c/", Signer.encodePath("/b/a//c/"));
    assertEquals("a=1&delimiter=%2F&prefix=x%20y", Signer.query(Map.of("prefix", "x y", "delimiter", "/", "a", "1")));
  }
}
