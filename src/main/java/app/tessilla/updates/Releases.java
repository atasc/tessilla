package app.tessilla.updates;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The versions of Tessilla published on GitHub, to tell the user when there is a newer one. Only
 * the address of the latest release is asked for: nothing about the user is sent.
 */
public final class Releases {

  /**
   * The latest release, without drafts and pre-releases, which GitHub leaves out of it.
   */
  public static final URI LATEST = URI.create("https://api.github.com/repos/atasc/tessilla/releases/latest");
  private static final String PAGES = "https://github.com/atasc/tessilla/releases/";
  private static final Duration TIMEOUT = Duration.ofSeconds(10);
  private static final Pattern VERSION = Pattern.compile("v?(\\d{1,9}(?:\\.\\d{1,9}){0,3})");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private Releases() {
  }

  /**
   * A published version, and the page where it can be downloaded.
   */
  public record Release(String version, String page) {
  }

  /**
   * The latest release, if it is newer than the version that runs. A version that is not made of
   * numbers, like that of a build that Gradle did not fill in, is never older.
   *
   * @throws IOException when GitHub cannot be reached or answers with something else
   */
  public static Optional<Release> newerThan(String current, HttpClient client, URI latest)
      throws IOException, InterruptedException {
    if (!VERSION.matcher(current.strip()).matches()) {
      return Optional.empty();
    }
    var request = HttpRequest.newBuilder(latest)
        .timeout(TIMEOUT)
        .header("Accept", "application/vnd.github+json")
        // GitHub refuses requests without one; the name of the program is enough.
        .header("User-Agent", "Tessilla/" + current.strip())
        .GET()
        .build();
    var response = client.send(request, HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() != 200) {
      throw new IOException("GitHub answered " + response.statusCode());
    }
    return parse(response.body()).filter(release -> isNewer(release.version(), current));
  }

  public static HttpClient client() {
    return HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NORMAL).build();
  }

  /**
   * The release in the answer of GitHub. Its page must be one of the releases of Tessilla: it is
   * opened in the browser.
   */
  static Optional<Release> parse(String json) throws IOException {
    try {
      var tree = JSON.readTree(json);
      var tag = VERSION.matcher(tree.path("tag_name").asString("").strip());
      var page = tree.path("html_url").asString("");
      if (!tag.matches() || tree.path("draft").asBoolean(false) || tree.path("prerelease").asBoolean(false)) {
        return Optional.empty();
      }
      return Optional.of(new Release(tag.group(1), page.startsWith(PAGES) ? page : PAGES + "latest"));
    } catch (JacksonException e) {
      throw new IOException("GitHub answered with something that is not JSON", e);
    }
  }

  /**
   * Compares the numbers one by one: 0.38.0 is newer than 0.37.2, and 1.0 than 0.99.
   */
  static boolean isNewer(String candidate, String current) {
    var first = VERSION.matcher(candidate.strip());
    var second = VERSION.matcher(current.strip());
    if (!first.matches() || !second.matches()) {
      return false;
    }
    var a = first.group(1).split("\\.");
    var b = second.group(1).split("\\.");
    for (int i = 0; i < Math.max(a.length, b.length); i++) {
      long x = i < a.length ? Long.parseLong(a[i]) : 0;
      long y = i < b.length ? Long.parseLong(b[i]) : 0;
      if (x != y) {
        return x > y;
      }
    }
    return false;
  }
}
