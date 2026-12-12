package app.tessilla.mcp;

import app.tessilla.storage.PrivateFile;
import app.tessilla.storage.UserDirectories;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

import static app.tessilla.i18n.Texts.tr;

/**
 * How assistants reach Tessilla with the Model Context Protocol. Kept apart from the preferences,
 * because the token is a secret: the file is readable only by its owner, and is never exported.
 *
 * @param enabled            whether the server runs
 * @param port               port on the loopback interface
 * @param confirmConnections whether the user must allow each connection that an assistant opens
 * @param otherServers       whether Claude, started by Tessilla, also reaches the MCP servers in the
 *                           configuration of the user, besides the one of Tessilla. Off by default:
 *                           each of them is a program of its own, started again for every
 *                           conversation, and the panel is here to work on the hosts of Tessilla
 * @param token              what clients must send to be served
 * @param model              the model of Claude, started by Tessilla: an alias like "opus" or a full
 *                           name; empty for the one that Claude Code chooses
 * @param effort             how hard Claude thinks, one of {@link #EFFORTS}; empty for its default
 */
public record McpSettings(boolean enabled, int port, boolean confirmConnections, boolean otherServers,
                          String token, String model, String effort) {

  public static final int DEFAULT_PORT = 47_821;
  /**
   * The aliases that Claude Code knows, for the latest model of each family.
   */
  public static final List<String> MODELS = List.of("fable", "opus", "sonnet", "haiku");
  public static final List<String> EFFORTS = List.of("low", "medium", "high", "xhigh", "max");
  /**
   * A model goes to Claude Code as an argument: letters, digits and the signs of its names only.
   */
  private static final Pattern MODEL = Pattern.compile("[A-Za-z0-9._:\\[\\]-]{1,100}");

  private static final JsonMapper JSON = JsonMapper.builder()
      .enable(SerializationFeature.INDENT_OUTPUT)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .build();

  public McpSettings {
    if (port < 1024 || port > 65_535) {
      throw new IllegalArgumentException(tr("mcp.portRange", 1024, 65_535));
    }
    if (token == null || token.length() < 32) {
      token = newToken();
    }
    model = model == null ? "" : model.strip();
    if (!model.isEmpty() && !MODEL.matcher(model).matches()) {
      throw new IllegalArgumentException(tr("mcp.invalidModel", model));
    }
    effort = effort == null ? "" : effort.strip();
    if (!effort.isEmpty() && !EFFORTS.contains(effort)) {
      throw new IllegalArgumentException(tr("mcp.invalidEffort", effort, String.join(", ", EFFORTS)));
    }
  }

  /**
   * With the model and the effort that Claude Code chooses.
   */
  public McpSettings(boolean enabled, int port, boolean confirmConnections, boolean otherServers, String token) {
    this(enabled, port, confirmConnections, otherServers, token, "", "");
  }

  /**
   * Disabled, with a new token.
   */
  public static McpSettings defaults() {
    return new McpSettings(false, DEFAULT_PORT, true, false, newToken());
  }

  public McpSettings withToken(String newToken) {
    return new McpSettings(enabled, port, confirmConnections, otherServers, newToken, model, effort);
  }

  public McpSettings withEnabled(boolean on) {
    return new McpSettings(on, port, confirmConnections, otherServers, token, model, effort);
  }

  public static String newToken() {
    var bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  public static Path defaultFile() {
    return UserDirectories.config().resolve("mcp.json");
  }

  /**
   * The saved settings, or new ones, which are saved so that the token stays the same.
   */
  public static McpSettings load(Path file) throws IOException {
    if (!Files.exists(file)) {
      var created = defaults();
      created.save(file);
      return created;
    }
    try {
      var settings = JSON.readValue(Files.readAllBytes(file), McpSettings.class);
      if (settings == null) {
        throw new IOException(tr("mcp.invalidFile", file));
      }
      return settings;
    } catch (JacksonException | IllegalArgumentException e) {
      throw new IOException(tr("mcp.invalidFile", file), e);
    }
  }

  public void save(Path file) throws IOException {
    PrivateFile.replace(file, JSON.writeValueAsBytes(this));
  }

  /**
   * The command that adds Tessilla to Claude Code.
   */
  public String claudeCommand(String url) {
    return "claude mcp add --transport http --scope user tessilla " + url
        + " --header \"Authorization: Bearer " + token + "\"";
  }
}
