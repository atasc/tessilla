package app.tessilla.settings;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginShortcutsTest {

    @TempDir
    Path folder;

    private Command command;

    @AfterEach
    void tearDown() {
        if (command != null) {
            Command.unregister(command);
        }
    }

    @Test
    void theCommandsOfPluginsComeAfterThoseOfTessilla() {
        command = Command.register("demo.toggle", "Toggle", Shortcut.parse("Ctrl+Alt+F12"));
        assertEquals(command, Command.values().getLast());
        assertTrue(Command.QUIT.compareTo(command) < 0);
        assertEquals(command, Command.valueOf("demo.toggle"));
        assertEquals(Shortcut.parse("Ctrl+Alt+F12"), Settings.defaults().shortcuts().get(command));
        // The constant was made before the plugin.
        assertNull(Settings.DEFAULT.shortcuts().get(command));
        Command.unregister(command);
        assertTrue(Command.find("demo.toggle").isEmpty());
        command = null;
        assertFalse(Command.QUIT.isPlugin());
        Command.unregister(Command.QUIT);
        assertEquals(Command.QUIT, Command.valueOf("QUIT"));
    }

    @Test
    void refusesNamesThatAreNotValidOrTaken() {
        assertThrows(IllegalArgumentException.class, () -> Command.register("toggle", "Toggle", null));
        assertThrows(IllegalArgumentException.class, () -> Command.register("Demo.toggle", "Toggle", null));
        command = Command.register("demo.toggle", "Toggle", null);
        assertThrows(IllegalArgumentException.class, () -> Command.register("demo.toggle", "Again", null));
    }

    @Test
    void savesTheShortcutOfACommandOfAPlugin() throws Exception {
        command = Command.register("demo.toggle", "Toggle", Shortcut.parse("Ctrl+Alt+F12"));
        var store = new SettingsStore(folder.resolve("settings.json"));
        assertEquals(Shortcut.parse("Ctrl+Alt+F12"), store.load().shortcuts().get(command));

        var shortcuts = new java.util.TreeMap<>(Settings.defaultShortcuts());
        shortcuts.put(command, Shortcut.parse("Ctrl+Alt+F11"));
        store.save(Settings.defaults().withShortcuts(shortcuts));
        assertEquals(Shortcut.parse("Ctrl+Alt+F11"), store.load().shortcuts().get(command));

        shortcuts.remove(command);
        store.save(Settings.defaults().withShortcuts(shortcuts));
        assertNull(store.load().shortcuts().get(command));
    }

    /** Otherwise turning a plugin off and on again would lose the shortcuts that the user chose for it. */
    @Test
    void keepsTheShortcutsOfPluginsThatAreNotLoaded() throws Exception {
        var file = folder.resolve("settings.json");
        var store = new SettingsStore(file);
        store.save(Settings.defaults());
        var text = Files.readString(file).replace("\"shortcuts\" : { }",
                "\"shortcuts\" : { \"other.command\" : \"Ctrl+Alt+F10\", \"QUIT\" : \"Ctrl+Alt+F9\" }");
        Files.writeString(file, text);

        var loaded = store.load();
        assertEquals(Shortcut.parse("Ctrl+Alt+F9"), loaded.shortcuts().get(Command.QUIT));
        store.save(loaded.withConfirmClose(false));
        var saved = Files.readString(file);
        assertTrue(saved.contains("\"other.command\" : \"Ctrl+Alt+F10\""), saved);

        command = Command.register("other.command", "Other", null);
        assertEquals(Shortcut.parse("Ctrl+Alt+F10"), store.load().shortcuts().get(command));
    }

    /** The panel of Claude was part of Tessilla before it became a plugin. */
    @Test
    void theShortcutOfClaudeGoesToItsPlugin() throws Exception {
        var file = folder.resolve("settings.json");
        var store = new SettingsStore(file);
        store.save(Settings.defaults());
        Files.writeString(file, Files.readString(file).replace("\"shortcuts\" : { }",
                "\"shortcuts\" : { \"CLAUDE\" : \"Ctrl+Alt+F8\" }"));

        // Without the plugin, the file is valid and keeps the shortcut, with its new name.
        store.save(store.load().withConfirmClose(false));
        var saved = Files.readString(file);
        assertTrue(saved.contains("\"assistant.toggle\" : \"Ctrl+Alt+F8\""), saved);
        assertFalse(saved.contains("CLAUDE"), saved);

        Files.writeString(file, saved.replace("assistant.toggle", "CLAUDE"));
        command = Command.register("assistant.toggle", "Claude", Shortcut.parse("Ctrl+Shift+B"));
        var loaded = store.load();
        assertEquals(Shortcut.parse("Ctrl+Alt+F8"), loaded.shortcuts().get(command));
        store.save(loaded);
        saved = Files.readString(file);
        assertTrue(saved.contains("\"assistant.toggle\" : \"Ctrl+Alt+F8\""), saved);
        assertFalse(saved.contains("CLAUDE"), saved);
    }
}
