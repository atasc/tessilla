package app.tessilla.updates;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ReleasesTest {

  private static final String LATEST = """
      {"tag_name": "v0.38.0", "html_url": "https://github.com/atasc/tessilla/releases/tag/v0.38.0",
       "draft": false, "prerelease": false, "name": "Tessilla 0.38.0"}
      """;

  private HttpServer github;
  private final AtomicInteger asked = new AtomicInteger();
  private volatile int status = 200;
  private volatile String answer = LATEST;
  private volatile String userAgent;

  @BeforeEach
  void start() throws IOException {
    github = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    github.createContext("/repos/atasc/tessilla/releases/latest", exchange -> {
      asked.incrementAndGet();
      userAgent = exchange.getRequestHeaders().getFirst("User-Agent");
      var body = answer.getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(status, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    github.start();
  }

  @AfterEach
  void stop() {
    github.stop(0);
  }

  private URI latest() {
    return URI.create("http://127.0.0.1:" + github.getAddress().getPort() + "/repos/atasc/tessilla/releases/latest");
  }

  @Test
  void comparesTheNumbersOneByOne() {
    assertTrue(Releases.isNewer("0.38.0", "0.37.0"));
    assertTrue(Releases.isNewer("v0.37.10", "0.37.9"), "10 comes after 9, not before as in text");
    assertTrue(Releases.isNewer("1.0", "0.99.9"));
    assertFalse(Releases.isNewer("0.37.0", "0.37.0"));
    assertFalse(Releases.isNewer("0.37", "0.37.0"));
    assertFalse(Releases.isNewer("0.36.5", "0.37.0"));
    assertFalse(Releases.isNewer("0.38.0", "${version}"), "a build without its version is never old");
  }

  @Test
  void saysWhenANewerVersionIsOut() throws Exception {
    try (var client = Releases.client()) {
      var newer = Releases.newerThan("0.37.0", client, latest());
      assertEquals(Optional.of(new Releases.Release("0.38.0",
          "https://github.com/atasc/tessilla/releases/tag/v0.38.0")), newer);
      assertEquals("Tessilla/0.37.0", userAgent, "only the name of the program, nothing about the user");
      assertEquals(Optional.empty(), Releases.newerThan("0.38.0", client, latest()));
      assertEquals(Optional.empty(), Releases.newerThan("0.39.1", client, latest()));

      // Without a version of its own, Tessilla does not even ask.
      int before = asked.get();
      assertEquals(Optional.empty(), Releases.newerThan("${version}", client, latest()));
      assertEquals(before, asked.get());

      // A page that is not of the releases of Tessilla is not opened.
      answer = LATEST.replace("https://github.com/atasc/tessilla/releases/tag/v0.38.0", "https://example.com/x");
      assertEquals("https://github.com/atasc/tessilla/releases/latest",
          Releases.newerThan("0.37.0", client, latest()).orElseThrow().page());

      answer = LATEST.replace("\"prerelease\": false", "\"prerelease\": true");
      assertEquals(Optional.empty(), Releases.newerThan("0.37.0", client, latest()));

      status = 403;
      assertThrows(IOException.class, () -> Releases.newerThan("0.37.0", client, latest()));
      status = 200;
      answer = "<html>rate limited</html>";
      assertThrows(IOException.class, () -> Releases.newerThan("0.37.0", client, latest()));
    }
  }
}
