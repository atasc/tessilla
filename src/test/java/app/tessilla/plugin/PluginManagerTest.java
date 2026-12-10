package app.tessilla.plugin;

import app.tessilla.plugin.PluginStatus.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginManagerTest {

    @TempDir
    Path temporary;

    private Path settings;
    private Path folder;
    private Path downloads;
    private PluginStatus assistant;

    @BeforeEach
    void prepare() {
        settings = temporary.resolve("config/plugins.json");
        folder = temporary.resolve("data/plugins");
        downloads = temporary.resolve("downloads");
        assistant = new PluginStatus("assistant", "Claude", "1.0.0", true, temporary.resolve("app.jar"),
                State.ACTIVE, "");
    }

    @Test
    void turnsPluginsOffAndOnForTheNextStart() throws IOException {
        var manager = manager(List.of(assistant));
        assertTrue(manager.enabled("assistant"));
        manager.setEnabled("assistant", false);
        assertFalse(manager.enabled("assistant"));
        assertEquals(Set.of("assistant"), PluginSettings.load(settings).disabled());
        // Another manager, as when the settings window opens again, reads what was saved.
        assertFalse(manager(List.of(assistant)).enabled("assistant"));
        manager.setEnabled("assistant", true);
        assertEquals(Set.of(), PluginSettings.load(settings).disabled());
    }

    @Test
    void installsAJarUnderItsIdAndReplacesAnEarlierVersion() throws IOException {
        var manager = manager(List.of(assistant));
        var jar = TestPlugins.jar(downloads, "notes");
        var inspection = manager.inspect(jar);
        assertTrue(inspection.installable(), inspection.problem());
        assertEquals("notes", inspection.info().id());
        assertFalse(manager.replaces(inspection));

        var installed = manager.install(inspection);
        assertEquals(folder.resolve("notes.jar"), installed);
        assertArrayEquals(Files.readAllBytes(jar), Files.readAllBytes(installed));
        assertTrue(manager.replaces(inspection));
        manager.install(inspection);
        try (var files = Files.list(folder)) {
            // No temporary file is left behind.
            assertEquals(List.of(installed), files.toList());
        }
        // The loader finds it at the next start.
        var found = new PluginLoader(TestPlugins.application(), List.of(folder)).external();
        assertEquals(List.of(installed), found.stream().map(PluginLoader.Candidate::source).toList());
    }

    @Test
    void refusesWhatThisTessillaCannotRun() throws IOException {
        var manager = manager(List.of(assistant));
        var noDescriptor = manager.inspect(TestPlugins.jar(downloads.resolve("empty.jar"), null,
                TestPlugins.className("empty"), TestPlugins.source("empty", ""), false));
        assertNull(noDescriptor.info());
        assertTrue(noDescriptor.problem().contains("tessilla-plugin.properties"), noDescriptor.problem());

        var builtIn = manager.inspect(TestPlugins.jar(downloads.resolve("assistant.jar"),
                TestPlugins.descriptor("assistant"), TestPlugins.className("assistant"),
                TestPlugins.source("assistant", ""), false));
        assertFalse(builtIn.installable());
        assertTrue(builtIn.problem().contains("assistant"), builtIn.problem());

        var newerApi = manager.inspect(TestPlugins.jar(downloads.resolve("future.jar"),
                TestPlugins.descriptor("future").replaceAll("api=.*", "api=2.0"), TestPlugins.className("future"),
                TestPlugins.source("future", ""), false));
        assertFalse(newerApi.installable());
        assertTrue(newerApi.problem().contains("2.0"), newerApi.problem());

        var preview = manager.inspect(TestPlugins.jar(downloads.resolve("preview.jar"),
                TestPlugins.descriptor("preview"), TestPlugins.className("preview"),
                TestPlugins.source("preview", ""), true));
        assertFalse(preview.installable());
        assertTrue(preview.problem().contains("--enable-preview"), preview.problem());

        var notAJar = Files.writeString(downloads.resolve("notes.txt"), "testo");
        assertFalse(manager.inspect(notAJar).installable());
        assertThrows(IllegalArgumentException.class, () -> manager.install(preview));
        assertFalse(Files.exists(folder));
    }

    @Test
    void removesOnlyTheJarsInstalledHere() throws IOException {
        var installed = TestPlugins.jar(folder, "notes");
        var elsewhere = TestPlugins.jar(downloads, "other");
        var notes = status("notes", installed, State.ACTIVE);
        var other = status("other", elsewhere, State.ACTIVE);
        var manager = manager(List.of(assistant, notes, other));
        assertTrue(manager.removable(notes));
        assertFalse(manager.removable(other));
        assertFalse(manager.removable(assistant));
        assertThrows(IllegalArgumentException.class, () -> manager.remove(other));
        assertTrue(Files.exists(elsewhere));

        manager.remove(notes);
        assertFalse(Files.exists(installed));
        assertFalse(manager.removable(notes));
    }

    @Test
    void onlyPluginsWithAnIdOfTheirOwnCanBeSwitched() {
        assertTrue(PluginManager.switchable(assistant));
        for (var state : State.values()) {
            var expected = state != State.INVALID && state != State.DUPLICATE;
            assertEquals(expected, PluginManager.switchable(status("x", folder.resolve("x.jar"), state)), state.name());
        }
    }

    @Test
    void anUnreadableListOfDisabledPluginsIsReported() throws IOException {
        Files.createDirectories(settings.getParent());
        Files.writeString(settings, "{ non è json");
        assertThrows(IOException.class, () -> manager(List.of(assistant)));
    }

    private PluginManager manager(List<PluginStatus> statuses) throws IOException {
        return new PluginManager(settings, folder, statuses, new ClassVersions(Runtime.version().feature()));
    }

    private static PluginStatus status(String id, Path source, State state) {
        return new PluginStatus(id, "Plugin " + id, "1.0.0", false, source, state, "");
    }
}
