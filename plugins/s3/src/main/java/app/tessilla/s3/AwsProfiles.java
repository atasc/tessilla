package app.tessilla.s3;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static app.tessilla.s3.Strings.tr;

/**
 * The profiles of the AWS CLI, in {@code ~/.aws/credentials} and {@code ~/.aws/config}, or where
 * {@code AWS_SHARED_CREDENTIALS_FILE} and {@code AWS_CONFIG_FILE} say. Only keys written in the files are
 * read: profiles that start a program or sign in through a browser are not supported.
 */
final class AwsProfiles {

  private final Path credentials;
  private final Path config;

  AwsProfiles(Path credentials, Path config) {
    this.credentials = credentials;
    this.config = config;
  }

  static AwsProfiles ofUser() {
    var home = Path.of(System.getProperty("user.home"), ".aws");
    return new AwsProfiles(fromEnvironment("AWS_SHARED_CREDENTIALS_FILE", home.resolve("credentials")),
        fromEnvironment("AWS_CONFIG_FILE", home.resolve("config")));
  }

  private static Path fromEnvironment(String name, Path usual) {
    var value = System.getenv(name);
    return value == null || value.isBlank() ? usual : Path.of(value);
  }

  /**
   * The keys of a profile. The config file can hold them too.
   */
  Credentials credentials(String profile) throws IOException {
    var values = new HashMap<String, String>();
    values.putAll(section(config, profile, true));
    values.putAll(section(credentials, profile, false));
    var key = values.getOrDefault("aws_access_key_id", "");
    var secret = values.getOrDefault("aws_secret_access_key", "");
    if (key.isEmpty() || secret.isEmpty()) {
      throw new IOException(tr("profile.noKeys", profile, credentials));
    }
    return new Credentials(key, secret, values.getOrDefault("aws_session_token", ""));
  }

  /**
   * The region of a profile, if it has one.
   */
  Optional<String> region(String profile) throws IOException {
    return Optional.ofNullable(section(config, profile, true).get("region")).filter(region -> !region.isEmpty());
  }

  /**
   * The names of the profiles, the default first.
   */
  List<String> names() throws IOException {
    var names = new java.util.TreeSet<String>();
    names.addAll(sections(credentials, false).keySet());
    names.addAll(sections(config, true).keySet());
    var result = new java.util.ArrayList<>(names);
    if (result.remove("default")) {
      result.addFirst("default");
    }
    return result;
  }

  /**
   * In the config file, the sections of the profiles other than the default are called "profile name".
   */
  private static Map<String, String> section(Path file, String profile, boolean config) throws IOException {
    return sections(file, config).getOrDefault(profile, Map.of());
  }

  private static Map<String, Map<String, String>> sections(Path file, boolean config) throws IOException {
    var sections = new HashMap<String, Map<String, String>>();
    if (!Files.isRegularFile(file)) {
      return sections;
    }
    Map<String, String> current = null;
    for (var raw : Files.readAllLines(file)) {
      var line = raw.strip();
      if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) {
        continue;
      }
      if (line.startsWith("[") && line.endsWith("]")) {
        var name = line.substring(1, line.length() - 1).strip();
        if (config && name.startsWith("profile ")) {
          name = name.substring("profile ".length()).strip();
        } else if (config && !name.equals("default")) {
          // Other sections, like sso-session or services.
          current = null;
          continue;
        }
        current = sections.computeIfAbsent(name, _ -> new HashMap<>());
        continue;
      }
      int equals = line.indexOf('=');
      // Indented lines belong to nested settings, which are not needed here.
      if (current != null && equals > 0 && !Character.isWhitespace(raw.charAt(0))) {
        current.put(line.substring(0, equals).strip().toLowerCase(java.util.Locale.ROOT),
            line.substring(equals + 1).strip());
      }
    }
    return sections;
  }
}
