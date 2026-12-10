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

/** The plugins that come with Tessilla, as it finds them on its class path. */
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
    void withoutItTessillaHasNoCommandForClaude() {
        host = new PluginHost(new PluginLoader(BuiltInPluginsTest.class.getClassLoader(), List.of()),
                Set.of("assistant"), false, ClassVersions.current(), new Services(), TestPlugins::noStore);
        host.start();
        assertTrue(Command.find("assistant.toggle").isEmpty());
        assertTrue(Command.values().stream().noneMatch(command -> command.name().contains("CLAUDE")));
        assertTrue(host.extensions().restorer("claude").isEmpty());
    }

    /** The plugin asks for these when it starts, and uses them only when the user opens the panel. */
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
