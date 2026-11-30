package app.tessera.settings;

import app.tessera.testing.Fx;
import io.github.vlaaad.ghosttyfx.TerminalView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SettingsTest {

    @TempDir
    Path directory;

    @Test
    void savesOnlyWhatDiffersFromTheDefaults() throws Exception {
        var file = directory.resolve("tessera/settings.json");
        var store = new SettingsStore(file);
        assertEquals(Settings.DEFAULT, store.load());
        assertFalse(Files.exists(file));

        var shortcuts = new EnumMap<>(Settings.defaultShortcuts());
        shortcuts.put(Command.NEW_TAB, Shortcut.parse("Ctrl+Alt+F5"));
        shortcuts.remove(Command.RENAME_TAB);
        var changed = new Settings("DejaVu Sans Mono", 18, 5, false, Theme.DARK, shortcuts);
        store.save(changed);
        assertEquals(changed, new SettingsStore(file).load());
        var text = Files.readString(file);
        assertTrue(text.contains("NEW_TAB") && text.contains("RENAME_TAB"));
        assertFalse(text.contains("CLOSE_PANE"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "null", "{}", "{\"version\":1}",
            "{\"version\":2,\"fontFamily\":\"\",\"fontSize\":14,\"lockMinutes\":15,\"restoreLayout\":true,\"shortcuts\":{}}",
            "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":14,\"lockMinutes\":15,\"restoreLayout\":true,"
                    + "\"theme\":\"PINK\",\"shortcuts\":{}}",
            "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":14,\"lockMinutes\":15,\"restoreLayout\":true,"
                    + "\"theme\":null,\"shortcuts\":{}}",
            "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":999,\"lockMinutes\":15,\"restoreLayout\":true,\"shortcuts\":{}}",
            "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":14,\"lockMinutes\":0,\"restoreLayout\":true,\"shortcuts\":{}}",
            "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":14,\"lockMinutes\":15,\"restoreLayout\":true,"
                    + "\"shortcuts\":{\"UNKNOWN\":\"\"}}",
            "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":14,\"lockMinutes\":15,\"restoreLayout\":true,"
                    + "\"shortcuts\":{\"NEW_TAB\":\"Ctrl+C\"}}",
            "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":14,\"lockMinutes\":15,\"restoreLayout\":true,"
                    + "\"shortcuts\":{\"NEW_TAB\":\"Ctrl+Alt+F5\",\"HOSTS\":\"Ctrl+Alt+F5\"}}"})
    void neverOverwritesFilesItCannotRead(String contents) throws Exception {
        var file = Files.writeString(directory.resolve("settings.json"), contents);
        var store = new SettingsStore(file);
        assertThrows(IOException.class, store::load);
        assertThrows(IOException.class, () -> store.save(Settings.DEFAULT));
        assertEquals(contents, Files.readString(file));
    }

    @Test
    void readsFilesSavedBeforeThemesAndKeepsTheRest() throws Exception {
        var file = Files.writeString(directory.resolve("settings.json"),
                "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":20,\"lockMinutes\":7,\"restoreLayout\":false,"
                        + "\"shortcuts\":{}}");
        var store = new SettingsStore(file);
        var loaded = store.load();
        assertEquals(new Settings("", 20, 7, false, Theme.SYSTEM, Settings.defaultShortcuts()), loaded);
        for (var theme : Theme.values()) {
            var changed = new Settings("", 20, 7, false, theme, loaded.shortcuts());
            store.save(changed);
            assertEquals(changed, store.load());
        }
    }

    /** The user may already use the default shortcut of a command added later. */
    @Test
    void chosenShortcutsWinOverDefaults() throws Exception {
        var file = Files.writeString(directory.resolve("settings.json"),
                "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":14,\"lockMinutes\":15,\"restoreLayout\":true,"
                        + "\"shortcuts\":{\"HOSTS\":\"Ctrl+Shift+I\"}}");
        var store = new SettingsStore(file);
        var loaded = store.load();
        assertEquals(Command.NEW_WINDOW.defaultShortcut(), loaded.shortcuts().get(Command.HOSTS));
        assertFalse(loaded.shortcuts().containsKey(Command.NEW_WINDOW));
        assertEquals(Command.QUIT.defaultShortcut(), loaded.shortcuts().get(Command.QUIT));
        store.save(loaded);
        assertEquals(loaded, store.load());
    }

    @Test
    void refusesDuplicates() {
        var shortcuts = new EnumMap<>(Settings.defaultShortcuts());
        shortcuts.put(Command.HOSTS, Command.NEW_TAB.defaultShortcut());
        var message = assertThrows(IllegalArgumentException.class,
                () -> new Settings("", 14, 15, true, Theme.SYSTEM, shortcuts)).getMessage();
        assertTrue(message.contains("Nuovo tab") && message.contains("Host SSH"), message);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "T", "Shift+T", "Ctrl+C", "Ctrl+D", "Ctrl+V", "Alt+B", "Alt+5", "F5", "Shift+UP", "Ctrl+LEFT",
            "Ctrl+Shift+F", "Ctrl+Shift+UP", "Ctrl+TAB", "Alt+ENTER", "Ctrl+SPACE", "Ctrl+ESCAPE", "Super+T",
            "Ctrl+", "", "Ctrl+Shift+Q1", "Ctrl+SHIFT"})
    void refusesCombinationsNeededByShellsAndTerminal(String text) {
        assertThrows(IllegalArgumentException.class, () -> Shortcut.parse(text));
    }

    @Test
    void matchesExactlyTheSameModifiers() {
        var shortcut = Shortcut.parse("Ctrl+Shift+T");
        assertEquals(shortcut, Shortcut.parse(shortcut.toString()));
        assertTrue(shortcut.matches(press(KeyCode.T, true, true, false, false)));
        assertFalse(shortcut.matches(press(KeyCode.T, true, false, false, false)));
        assertFalse(shortcut.matches(press(KeyCode.T, true, true, true, false)));
        assertFalse(shortcut.matches(press(KeyCode.T, true, true, false, true)));
        assertEquals(shortcut, Shortcut.of(press(KeyCode.T, true, true, false, false)));
        assertThrows(IllegalArgumentException.class, () -> Shortcut.of(press(KeyCode.T, true, true, false, true)));
    }

    /** If an update of GhosttyFX adds a shortcut, this test says that it must be reserved. */
    @Test
    @EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
    void everyShortcutOfTheTerminalIsReserved() throws Exception {
        Fx.start();
        var view = Fx.call(() -> new TerminalView((_, _) -> {
            throw new IOException("not used");
        }));
        try {
            var used = Fx.call(view::defaultTerminalShortcuts);
            assertFalse(used.isEmpty());
            for (var shortcut : used) {
                var combination = (KeyCodeCombination) shortcut.combination();
                assertThrows(IllegalArgumentException.class, () -> new Shortcut(combination.getCode(),
                        isDown(combination.getControl()) || isDown(combination.getShortcut()),
                        isDown(combination.getAlt()), isDown(combination.getShift())), combination.getName());
            }
        } finally {
            Fx.call(() -> {
                view.close();
                return null;
            });
        }
    }

    private static boolean isDown(KeyCombination.ModifierValue modifier) {
        return modifier == KeyCombination.ModifierValue.DOWN;
    }

    private static KeyEvent press(KeyCode key, boolean ctrl, boolean shift, boolean alt, boolean meta) {
        return new KeyEvent(KeyEvent.KEY_PRESSED, "", "", key, shift, ctrl, alt, meta);
    }
}
