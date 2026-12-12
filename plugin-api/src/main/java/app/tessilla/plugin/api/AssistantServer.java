package app.tessilla.plugin.api;

import java.io.IOException;
import java.util.Optional;

/**
 * The MCP server of Tessilla, through which assistants like Claude use the saved hosts. It belongs to
 * Tessilla: plugins only start assistants that reach it.
 */
public interface AssistantServer {

  /**
   * Where the server is, while it runs.
   *
   * @param token        what assistants send to be served
   * @param panelToken   for a panel that asks the user before each tool: with it, Tessilla does not
   *                     ask again before connecting
   * @param otherServers whether the user allows assistants started by Tessilla to reach also the MCP
   *                     servers of their own configuration
   */
  record Server(String url, String token, String panelToken, boolean otherServers) {
  }

  /**
   * The server, if it runs.
   */
  Optional<Server> running();

  /**
   * The model that the user chose for the assistants started by Tessilla, as Claude Code takes it
   * (an alias like "opus", or a full name), or empty for its own choice. Also without the server.
   */
  default String model() {
    return "";
  }

  /**
   * How hard the assistants think, as Claude Code takes it ("low" up to "max"), or empty for its
   * default.
   */
  default String effort() {
    return "";
  }

  /**
   * Whether the user turned the server on.
   */
  boolean enabled();

  /**
   * Turns the server on and saves the choice. Then see {@link #problem()}.
   */
  void enable() throws IOException;

  /**
   * Why the server does not run although it is enabled, or empty.
   */
  String problem();

  /**
   * Shows what the assistants have done, in a window of Tessilla. Use it on the JavaFX thread.
   */
  void showActivity();

  /**
   * The name of the saved host with an id, as the tools of the server name hosts.
   */
  Optional<String> hostName(String id);
}
