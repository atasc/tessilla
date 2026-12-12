package app.tessilla.assistant;

import app.tessilla.mcp.McpSettings;
import app.tessilla.plugin.ProgramSessions;
import app.tessilla.plugin.api.AssistantServer;
import app.tessilla.storage.PrivateFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class ClaudeCodeTest {

  private static final String TOKEN = McpSettings.newToken();
  private static final AssistantServer.Server SERVER = new AssistantServer.Server("http://127.0.0.1:47821/mcp", TOKEN,
      "token-del-pannello-1234567890", false);
  /**
   * With the option of the settings on: Claude also reaches the servers of the user.
   */
  private static final AssistantServer.Server WITH_OTHERS = new AssistantServer.Server("http://127.0.0.1:47821/mcp",
      TOKEN, "token-del-pannello-1234567890", true);

  @TempDir
  Path directory;

  @Test
  void findsTheProgramInThePathThenWhereItIsUsuallyInstalled() throws Exception {
    var home = directory.resolve("home");
    var bin = Files.createDirectories(directory.resolve("bin"));
    var installed = program(home.resolve(".local/bin"), "");
    assertEquals(Optional.of(installed), ClaudeCode.find(bin + ":/nonexistent", home));

    var inPath = program(bin, "");
    assertEquals(Optional.of(inPath), ClaudeCode.find(":" + bin, home));

    Files.setPosixFilePermissions(inPath, PosixFilePermissions.fromString("rw-------"));
    Files.setPosixFilePermissions(installed, PosixFilePermissions.fromString("rw-------"));
    assertEquals(Optional.empty(), ClaudeCode.find(bin.toString(), home));
    assertEquals(Optional.empty(), ClaudeCode.find(null, directory.resolve("empty")));
  }

  @Test
  void givesClaudeTheServerWithoutShowingTheToken() throws Exception {
    var config = directory.resolve("state/claude-mcp.json");
    var claude = new ClaudeCode(config, () -> Optional.of(SERVER), Optional::empty, PrivateFile::replace);
    var command = claude.command(Path.of("/usr/bin/claude"), Optional.of(SERVER));

    assertEquals(List.of("/usr/bin/claude", "--mcp-config", config.toString(), "--strict-mcp-config",
        "--append-system-prompt", ClaudeCode.CONTEXT), command);
    assertFalse(String.join(" ", command).contains(TOKEN));
    var written = Json.MAPPER.readTree(Files.readString(config)).path("mcpServers").path("tessilla");
    assertEquals("http", written.path("type").asString());
    assertEquals(SERVER.url(), written.path("url").asString());
    assertEquals("Bearer " + TOKEN, written.path("headers").path("Authorization").asString());
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(config)));

    assertEquals(List.of("/usr/bin/claude"), claude.command(Path.of("/usr/bin/claude"), Optional.empty()));

    // With the option on, nothing is said, and Claude Code adds the servers of the user itself.
    var withOthers = new ClaudeCode(config, () -> Optional.of(WITH_OTHERS), Optional::empty,
        PrivateFile::replace)
        .command(Path.of("/usr/bin/claude"), Optional.of(WITH_OTHERS));
    assertEquals(List.of("/usr/bin/claude", "--mcp-config", config.toString(),
        "--append-system-prompt", ClaudeCode.CONTEXT), withOthers);

    // The model and the effort chosen in the settings, read at every start.
    var choice = new java.util.concurrent.atomic.AtomicReference<>(new ClaudeCode.Choice("opus", "high"));
    var chosen = new ClaudeCode(config, () -> Optional.of(SERVER), Optional::empty, PrivateFile::replace, choice::get);
    assertEquals(List.of("/usr/bin/claude", "--model", "opus", "--effort", "high"),
        chosen.command(Path.of("/usr/bin/claude"), Optional.of(SERVER)).subList(0, 5));
    choice.set(new ClaudeCode.Choice("", "max"));
    assertEquals(List.of("/usr/bin/claude", "--effort", "max", "--mcp-config"),
        chosen.command(Path.of("/usr/bin/claude"), Optional.of(SERVER)).subList(0, 4));

    // The panel has a token of its own, in a file of its own, so a tab open at the same time keeps its.
    var panel = claude.command(Path.of("/usr/bin/claude"), Optional.of(SERVER), true);
    assertEquals(claude.panelConfigFile().toString(), panel.get(2));
    var panelWritten = Json.MAPPER.readTree(Files.readString(claude.panelConfigFile()));
    assertEquals("Bearer " + SERVER.panelToken(),
        panelWritten.path("mcpServers").path("tessilla").path("headers").path("Authorization").asString());
    assertEquals("Bearer " + TOKEN, Json.MAPPER.readTree(Files.readString(config))
        .path("mcpServers").path("tessilla").path("headers").path("Authorization").asString());
  }

  @Test
  void startsClaudeInATerminal() throws Exception {
    // A stand-in for Claude, which shows its arguments.
    var fake = program(directory.resolve("bin"), "#!/bin/sh\nprintf '%s|' \"$@\"\necho fine\n");
    var config = directory.resolve("claude-mcp.json");
    var factory = new ClaudeCode(config, () -> Optional.of(SERVER), () -> Optional.of(fake), PrivateFile::replace)
        .program();
    assertEquals("Claude", factory.title());
    assertEquals(ClaudeCode.KEY, factory.key());

    try (var session = ProgramSessions.of(factory).open(80, 24, null)) {
      var output = new ByteArrayOutputStream();
      session.output().transferTo(output);
      var text = output.toString(UTF_8);
      assertTrue(text.contains("--mcp-config|" + config + "|--strict-mcp-config|--append-system-prompt|"),
          text);
      assertTrue(text.contains("fine"), text);
    }
  }

  @Test
  void saysHowToInstallClaude() {
    var factory = new ClaudeCode(directory.resolve("c.json"), Optional::empty, Optional::empty,
        PrivateFile::replace).program();
    var error = assertThrows(IOException.class, () -> ProgramSessions.of(factory).open(80, 24, null));
    assertTrue(error.getMessage().startsWith("Claude Code non è installato"), error.getMessage());
  }

  private static Path program(Path folder, String text) throws IOException {
    Files.createDirectories(folder);
    var file = folder.resolve("claude");
    Files.writeString(file, text);
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    return file;
  }
}
