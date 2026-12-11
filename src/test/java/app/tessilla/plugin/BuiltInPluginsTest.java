package app.tessilla.plugin;

import app.tessilla.plugin.PluginStatus.State;
import app.tessilla.plugin.api.AssistantServer;
import app.tessilla.plugin.api.Dialogs;
import app.tessilla.plugin.api.Windows;
import app.tessilla.settings.Command;
import app.tessilla.settings.Shortcut;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The plugins that come with Tessilla, as it finds them on its class path.
 */
class BuiltInPluginsTest {

  @TempDir
  Path folder;

  private PluginHost host;

  @AfterEach
  void tearDown() {
    if (host != null) {
      host.stop();
    }
  }

  @Test
  void thePanelOfClaudeIsAPlugin() {
    host = new PluginHost(new PluginLoader(BuiltInPluginsTest.class.getClassLoader(), List.of()), Set.of(),
        false, ClassVersions.current(), new Services(),
        id -> new Folders(folder.resolve("config").resolve(id), folder.resolve("state").resolve(id),
            folder.resolve("cache").resolve(id)));
    host.start();
    var assistant = host.plugins().stream().filter(status -> status.id().equals("assistant")).findFirst()
        .orElseThrow();
    assertEquals(State.ACTIVE, assistant.state(), assistant.problem());
    assertTrue(assistant.builtIn());
    assertEquals("Claude", assistant.name());

    var toggle = Command.find("assistant.toggle").orElseThrow();
    assertEquals(Shortcut.parse("Ctrl+Shift+B"), toggle.defaultShortcut());
    assertEquals("Chatta con Claude", toggle.label());
    assertEquals("✦", host.extensions().button(toggle).orElseThrow());
    var program = host.extensions().restorer("claude").orElseThrow().get();
    assertEquals("claude", program.key());
    assertEquals("Claude", program.title());
  }

  @Test
  void theFilesOfAmazonS3AreAPlugin() throws Exception {
    var config = java.nio.file.Files.createDirectories(folder.resolve("config").resolve("s3"));
    java.nio.file.Files.writeString(config.resolve("accounts.json"), """
        {"version": 1, "accounts": [{"id": "uno", "name": "Lavoro", "profile": "default"}]}
        """);
    host = new PluginHost(new PluginLoader(BuiltInPluginsTest.class.getClassLoader(), List.of()), Set.of(),
        false, ClassVersions.current(), new Services(),
        id -> new Folders(folder.resolve("config").resolve(id), folder.resolve("state").resolve(id),
            folder.resolve("cache").resolve(id)));
    host.start();
    var s3 = host.plugins().stream().filter(status -> status.id().equals("s3")).findFirst().orElseThrow();
    assertEquals(State.ACTIVE, s3.state(), s3.problem());
    assertTrue(s3.builtIn());
    assertEquals("Amazon S3", s3.name());

    var open = Command.find("s3.open").orElseThrow();
    assertEquals("Apri i file di Amazon S3", open.label());
    assertEquals("☁", host.extensions().button(open).orElseThrow());
    var restorer = host.extensions().storeRestorer("s3:uno").orElseThrow();
    var store = restorer.apply("s3:uno");
    assertEquals("Lavoro", store.title());
    assertEquals("s3:uno", store.key());
    var missing = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
        () -> restorer.apply("s3:due"));
    assertTrue(missing.getMessage().contains("non esiste più"), missing.getMessage());
    assertTrue(host.extensions().storeRestorer("claude").isEmpty());
  }

  @Test
  void withoutItTessillaHasNoCommandForClaude() {
    host = new PluginHost(new PluginLoader(BuiltInPluginsTest.class.getClassLoader(), List.of()),
        Set.of("assistant"), false, ClassVersions.current(), new Services(), TestPlugins::noStore);
    host.start();
    assertTrue(Command.find("assistant.toggle").isEmpty());
    assertTrue(Command.values().stream().noneMatch(command -> command.name().contains("CLAUDE")));
    assertTrue(host.extensions().restorer("claude").isEmpty());
  }

  /**
   * The plugin asks for these when it starts, and uses them only when the user opens the panel.
   */
  private static final class Services implements AppServices {

    @Override
    public Windows windows() {
      throw new UnsupportedOperationException();
    }

    @Override
    public Dialogs dialogs() {
      return null;
    }

    @Override
    public AssistantServer assistants() {
      return new AssistantServer() {
        @Override
        public Optional<Server> running() {
          return Optional.empty();
        }

        @Override
        public boolean enabled() {
          return false;
        }

        @Override
        public void enable() {
        }

        @Override
        public String problem() {
          return "";
        }

        @Override
        public void showActivity() {
        }

        @Override
        public Optional<String> hostName(String id) {
          return Optional.empty();
        }
      };
    }
  }
}
