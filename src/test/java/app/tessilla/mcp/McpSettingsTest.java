package app.tessilla.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class McpSettingsTest {

  @TempDir
  Path directory;

  @Test
  void keepsTheModelAndTheEffortOfClaude() throws Exception {
    var file = directory.resolve("mcp.json");
    var settings = McpSettings.defaults();
    assertEquals("", settings.model());
    assertEquals("", settings.effort());

    var chosen = new McpSettings(true, 47_821, true, false, settings.token(), " opus[1m] ", "xhigh");
    assertEquals("opus[1m]", chosen.model());
    chosen.save(file);
    assertEquals(chosen, McpSettings.load(file));
    // Turned on from the panel, the server keeps them, as a new token does.
    assertEquals("xhigh", chosen.withEnabled(false).effort());
    assertEquals("opus[1m]", chosen.withToken(McpSettings.newToken()).model());

    assertThrows(IllegalArgumentException.class,
        () -> new McpSettings(true, 47_821, true, false, settings.token(), "opus --dangerously", ""));
    assertThrows(IllegalArgumentException.class,
        () -> new McpSettings(true, 47_821, true, false, settings.token(), "", "huge"));
  }

  @Test
  void readsTheFilesWrittenBeforeTheModel() throws Exception {
    var file = directory.resolve("mcp.json");
    var token = McpSettings.newToken();
    Files.writeString(file, """
        {"enabled": true, "port": 47821, "confirmConnections": true, "otherServers": false, "token": "%s"}
        """.formatted(token));
    var settings = McpSettings.load(file);
    assertEquals(token, settings.token());
    assertEquals("", settings.model());
    assertEquals("", settings.effort());
  }
}
