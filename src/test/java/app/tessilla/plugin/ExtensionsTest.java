package app.tessilla.plugin;

import app.tessilla.plugin.PluginStatus.State;
import app.tessilla.plugin.api.Commands;
import app.tessilla.plugin.api.PluginContext;
import app.tessilla.settings.Command;
import app.tessilla.settings.Shortcut;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static app.tessilla.plugin.TestPlugins.className;
import static app.tessilla.plugin.TestPlugins.descriptor;
import static app.tessilla.plugin.TestPlugins.source;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtensionsTest {

    @TempDir
    Path folder;

    private Path installed;
    private PluginHost host;

    @BeforeEach
    void setUp() {
        installed = folder.resolve("plugins");
        PluginEvents.takeAll();
        PluginEvents.context = null;
    }

    /** Commands are global: what a test leaves would be seen by the others. */
    @AfterEach
    void tearDown() {
        if (host != null) {
            host.stop();
        }
        PluginEvents.context = null;
    }

    @Test
    void takesWhatAPluginRegistersAndTakesItAwayWhenItStops() {
        plugin("demo", """
                var texts = context.texts();
                var command = context.commands().register("toggle", texts.tr("toggle"), "Ctrl+Alt+F12",
                        window -> PluginEvents.add("toggled"));
                context.toolbar().add(command, "✦");
                context.sessions().restore("demo:tab", () -> new Program() {
                    public List<String> command() { return List.of("true"); }
                    public String title() { return texts.tr("tab", 3); }
                });
                context.settings().add(texts.tr("page"), () -> null);
                """, Map.of(
                "tessilla-plugin/demo/messages_en.properties", "toggle=Toggle\ntab=Tab {0}\npage=Demo\n",
                "tessilla-plugin/demo/messages_it.properties", "toggle=Mostra o nascondi\ntab=Scheda {0}\n"));
        host = host();
        host.start();
        assertEquals(State.ACTIVE, host.plugins().getFirst().state());
        var extensions = host.extensions();

        var command = Command.find("demo.toggle").orElseThrow();
        assertTrue(command.isPlugin());
        assertEquals("Mostra o nascondi", command.label());
        assertEquals(Shortcut.parse("Ctrl+Alt+F12"), command.defaultShortcut());
        assertEquals(command, Command.values().getLast());
        assertEquals(List.of(command), extensions.commands().stream().map(Extensions.PluginCommand::command).toList());
        assertEquals("✦", extensions.button(command).orElseThrow());
        extensions.commands().getFirst().action().accept(null);
        assertEquals(List.of("demo started", "toggled"), PluginEvents.takeAll());

        // Italian, and English for what the Italian file does not have.
        assertEquals("Scheda 3", extensions.restorer("demo:tab").orElseThrow().get().title());
        assertEquals(List.of("Demo"), extensions.pages().stream().map(Extensions.Page::title).toList());

        host.stop();
        host = null;
        assertTrue(Command.find("demo.toggle").isEmpty());
        assertEquals(List.of(), extensions.commands());
        assertTrue(extensions.button(command).isEmpty());
        assertTrue(extensions.restorer("demo:tab").isEmpty());
        assertEquals(List.of(), extensions.pages());
    }

    @Test
    void aCommandHasNoDefaultShortcutIfAnotherHasIt() {
        plugin("demo", """
                context.commands().register("tab", "New tab", "Ctrl+Shift+T", window -> { });
                """, Map.of());
        host = host();
        host.start();
        assertNull(Command.find("demo.tab").orElseThrow().defaultShortcut());
    }

    @Test
    void whatAPluginRegisteredGoesAwayIfItFails() {
        plugin("demo", """
                var command = context.commands().register("toggle", "Toggle", null, window -> { });
                context.toolbar().add(command, "✦");
                context.sessions().restore("demo:tab", () -> null);
                context.settings().add("Demo", () -> null);
                throw new IllegalStateException("boom");
                """, Map.of());
        host = host();
        host.start();
        assertEquals(State.FAILED, host.plugins().getFirst().state());
        assertTrue(Command.find("demo.toggle").isEmpty());
        assertEquals(List.of(), host.extensions().commands());
        assertTrue(host.extensions().restorer("demo:tab").isEmpty());
        assertEquals(List.of(), host.extensions().pages());
    }

    @Test
    void aPluginRegistersOnlyWhileItStarts() {
        plugin("demo", "PluginEvents.context = context;", Map.of());
        host = host();
        host.start();
        var context = (PluginContext) PluginEvents.context;
        assertThrows(IllegalStateException.class,
                () -> context.commands().register("late", "Late", null, window -> { }));
        assertThrows(IllegalStateException.class, () -> context.settings().add("Late", () -> null));
    }

    @Test
    void twoPluginsCannotBringBackTheSameTabs() {
        plugin("alpha", "context.sessions().restore(\"tab\", () -> null);", Map.of());
        plugin("beta", "context.sessions().restore(\"tab\", () -> null);", Map.of());
        host = host();
        host.start();
        assertEquals(State.ACTIVE, host.plugins().getFirst().state());
        assertEquals(State.FAILED, host.plugins().getLast().state());
        assertTrue(host.extensions().restorer("tab").isPresent());
    }

    @Test
    void aButtonNeedsACommandOfTessilla() {
        plugin("demo", """
                context.toolbar().add(new Commands.Command() {
                    public String id() { return "fake"; }
                    public void close() { }
                }, "x");
                """, Map.of());
        host = host();
        host.start();
        assertEquals(State.FAILED, host.plugins().getFirst().state());
    }

    @Test
    void givesEachPluginItsOwnFolders() throws Exception {
        plugin("demo", """
                java.nio.file.Files.writeString(context.store().stateFolder().resolve("history"), "ok");
                """, Map.of());
        host = new PluginHost(new PluginLoader(TestPlugins.application(), List.of(installed)), Set.of(), false,
                ClassVersions.current(), AppServices.NONE,
                id -> new Folders(folder.resolve("config").resolve(id), folder.resolve("state").resolve(id),
                        folder.resolve("cache").resolve(id)));
        host.start();
        assertEquals("ok", Files.readString(folder.resolve("state/demo/history")));
    }

    private void plugin(String id, String onStart, Map<String, String> resources) {
        var code = source(id, onStart).replace("import app.tessilla.plugin.api.PluginContext;",
                "import app.tessilla.plugin.api.*;\nimport java.util.List;");
        TestPlugins.jar(installed.resolve(id + ".jar"), descriptor(id), className(id), code, false, resources);
    }

    private PluginHost host() {
        return new PluginHost(new PluginLoader(TestPlugins.application(), List.of(installed)), Set.of(), false,
                ClassVersions.current(), AppServices.NONE, TestPlugins::noStore);
    }
}
