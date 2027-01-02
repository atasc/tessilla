package app.tessilla.settings;

import app.tessilla.i18n.Language;
import app.tessilla.testing.Fx;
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
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

class SettingsTest {

  @TempDir
  Path directory;

  @Test
  void savesOnlyWhatDiffersFromTheDefaults() throws Exception {
    var file = directory.resolve("tessilla/settings.json");
    var store = new SettingsStore(file);
    assertEquals(Settings.DEFAULT, store.load());
    assertFalse(Files.exists(file));

    var shortcuts = new TreeMap<>(Settings.defaultShortcuts());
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
    // They were saved when Tessilla was only in Italian. Without a file, it follows the system.
    assertEquals(new Settings("", 20, 7, false, Theme.SYSTEM, Settings.defaultShortcuts())
        .withLanguage(Language.ITALIAN), loaded);
    assertEquals(Language.SYSTEM, new SettingsStore(directory.resolve("missing.json")).load().language());
    for (var language : Language.values()) {
      store.save(loaded.withLanguage(language));
      assertEquals(language, store.load().language());
    }
    for (var theme : Theme.values()) {
      var changed = new Settings("", 20, 7, false, theme, loaded.shortcuts());
      store.save(changed);
      assertEquals(changed, store.load());
    }
  }

  @Test
  void savesTheNumberOfFilesAndReadsFilesWithoutIt() throws Exception {
    var file = Files.writeString(directory.resolve("settings.json"),
        "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":20,\"lockMinutes\":7,\"restoreLayout\":false,"
            + "\"theme\":\"DARK\",\"shortcuts\":{}}");
    var store = new SettingsStore(file);
    var loaded = store.load();
    assertEquals(6, loaded.transfers());
    for (int transfers : new int[]{Settings.MIN_TRANSFERS, 3, Settings.MAX_TRANSFERS}) {
      var changed = loaded.withTransfers(transfers);
      store.save(changed);
      assertEquals(changed, store.load());
      assertEquals(transfers, changed.withColors(ColorSettings.DEFAULT).transfers(), "lost with the colors");
    }
    assertEquals(20, store.load().fontSize());
    for (int transfers : new int[]{-1, 0, 9}) {
      assertThrows(IllegalArgumentException.class, () -> loaded.withTransfers(transfers));
    }
    var text = Files.readString(file);
    var invalid = text.replaceAll("\"transfers\" : \\d+", "\"transfers\" : 99");
    assertFalse(text.equals(invalid));
    Files.writeString(file, invalid);
    assertThrows(IOException.class, store::load);
  }

  @Test
  void savesWhetherToConfirmClosingAndReadsFilesWithoutIt() throws Exception {
    var file = Files.writeString(directory.resolve("settings.json"),
        "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":20,\"lockMinutes\":7,\"restoreLayout\":false,"
            + "\"theme\":\"DARK\",\"shortcuts\":{}}");
    var store = new SettingsStore(file);
    var loaded = store.load();
    assertTrue(loaded.confirmClose(), "files saved before the choice existed keep asking");
    assertTrue(Settings.DEFAULT.confirmClose());
    for (boolean confirm : new boolean[]{false, true}) {
      var changed = loaded.withConfirmClose(confirm);
      store.save(changed);
      assertEquals(changed, store.load());
      assertEquals(confirm, changed.withColors(ColorSettings.DEFAULT).withTransfers(3)
          .withLanguage(Language.ENGLISH).confirmClose(), "lost with the other changes");
    }
    assertEquals(20, store.load().fontSize());
  }

  @Test
  void savesWhetherToCheckForNewVersionsAndReadsFilesWithoutIt() throws Exception {
    var file = Files.writeString(directory.resolve("settings.json"),
        "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":20,\"lockMinutes\":7,\"restoreLayout\":false,"
            + "\"theme\":\"DARK\",\"shortcuts\":{}}");
    var store = new SettingsStore(file);
    var loaded = store.load();
    assertTrue(loaded.checkUpdates(), "files saved before the choice existed check");
    assertTrue(Settings.DEFAULT.checkUpdates());
    var off = loaded.withCheckUpdates(false);
    store.save(off);
    assertEquals(off, store.load());
    assertFalse(off.withConfirmClose(false).withTransfers(3).withLanguage(Language.ENGLISH).checkUpdates(),
        "lost with the other changes");
  }

  @Test
  void savesWhetherToShowNotificationsOnTheDesktop() throws Exception {
    var file = Files.writeString(directory.resolve("settings.json"),
        "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":20,\"lockMinutes\":7,\"restoreLayout\":false,"
            + "\"theme\":\"DARK\",\"shortcuts\":{}}");
    var store = new SettingsStore(file);
    var loaded = store.load();
    assertTrue(loaded.desktopNotices(), "files saved before the choice existed show them");
    assertTrue(Settings.DEFAULT.desktopNotices());
    var off = loaded.withDesktopNotices(false);
    store.save(off);
    assertEquals(off, store.load());
    assertFalse(off.withCheckUpdates(false).withConfirmClose(false).withTransfers(3).withLanguage(Language.ENGLISH)
        .withColors(ColorSettings.DEFAULT).withShortcuts(Settings.defaultShortcuts()).withNativeWindow(false)
        .withEditors(EditorSettings.DEFAULT).desktopNotices(), "lost with the other changes");
  }

  @Test
  void savesWhetherToUseTheNativeWindow() throws Exception {
    var file = Files.writeString(directory.resolve("settings.json"),
        "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":20,\"lockMinutes\":7,\"restoreLayout\":false,"
            + "\"theme\":\"DARK\",\"shortcuts\":{}}");
    var store = new SettingsStore(file);
    var loaded = store.load();
    assertTrue(loaded.nativeWindow(), "files saved before the choice existed keep the title bar");
    assertTrue(Settings.DEFAULT.nativeWindow());
    var off = loaded.withNativeWindow(false);
    store.save(off);
    assertEquals(off, store.load());
    assertFalse(off.withCheckUpdates(false).withConfirmClose(false).withTransfers(3).withLanguage(Language.ENGLISH)
        .withColors(ColorSettings.DEFAULT).withShortcuts(Settings.defaultShortcuts()).nativeWindow(),
        "lost with the other changes");
  }

  @Test
  void readsTheChoiceUnderItsFormerNameWithTheOppositeMeaning() throws Exception {
    var start = "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":20,\"lockMinutes\":7,"
        + "\"restoreLayout\":false,\"theme\":\"DARK\",\"shortcuts\":{},\"tabsInTitleBar\":";
    var tabs = new SettingsStore(Files.writeString(directory.resolve("tabs.json"), start + "true}"));
    assertFalse(tabs.load().nativeWindow());
    var plain = new SettingsStore(Files.writeString(directory.resolve("plain.json"), start + "false}"));
    assertTrue(plain.load().nativeWindow());
    // Saved again, only the new name.
    tabs.save(tabs.load());
    var saved = Files.readString(directory.resolve("tabs.json"));
    assertFalse(saved.contains("tabsInTitleBar"));
    assertTrue(saved.contains("\"nativeWindow\" : false"), saved);
  }

  @Test
  void savesColorsAndReadsFilesWithoutThem() throws Exception {
    var file = Files.writeString(directory.resolve("settings.json"),
        "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":20,\"lockMinutes\":7,\"restoreLayout\":false,"
            + "\"theme\":\"DARK\",\"shortcuts\":{}}");
    var store = new SettingsStore(file);
    var loaded = store.load();
    assertEquals(ColorSettings.DEFAULT, loaded.colors());
    var mine = new TerminalColors(" Mio ", "#FFFFFF", "#000000", "#ff0000",
        Collections.nCopies(TerminalColors.COLORS, "#123abc"));
    assertEquals("Mio", mine.name());
    assertEquals("#ffffff", mine.foreground());
    var changed = loaded.withColors(new ColorSettings(null, mine, List.of(mine), true, false));
    store.save(changed);
    assertEquals(changed, new SettingsStore(file).load());

    // A color that is not valid makes the whole file invalid, and it is not replaced.
    var broken = Files.readString(file).replace("#123abc", "url(http://x)");
    Files.writeString(file, broken);
    assertThrows(IOException.class, store::load);
    assertThrows(IOException.class, () -> store.save(Settings.DEFAULT));
    assertEquals(broken, Files.readString(file));
  }

  @Test
  void refusesInvalidSchemes() {
    var colors = Collections.nCopies(TerminalColors.COLORS, "#000000");
    for (var name : List.of("", "  ", "a\nb", "a\u202eb", "x".repeat(TerminalColors.MAX_NAME + 1))) {
      assertThrows(IllegalArgumentException.class,
          () -> new TerminalColors(name, "#000000", "#000000", "#000000", colors), name);
    }
    for (var color : List.of("", "red", "#fff", "#00000g", "#000000; -fx-x: y", "#00000000")) {
      assertThrows(IllegalArgumentException.class,
          () -> new TerminalColors("a", color, "#000000", "#000000", colors), color);
    }
    assertThrows(IllegalArgumentException.class,
        () -> new TerminalColors("a", "#000000", "#000000", "#000000", colors.subList(0, 8)));
    var a = new TerminalColors("a", "#000000", "#000000", "#000000", colors);
    var b = new TerminalColors("A", "#ffffff", "#000000", "#000000", colors);
    assertThrows(IllegalArgumentException.class, () -> ColorSettings.DEFAULT.withCustom(List.of(a, b)));
  }

  /**
   * The user may already use the default shortcut of a command added later.
   */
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
    var shortcuts = new TreeMap<>(Settings.defaultShortcuts());
    shortcuts.put(Command.HOSTS, Command.NEW_TAB.defaultShortcut());
    var message = assertThrows(IllegalArgumentException.class,
        () -> new Settings("", 14, 15, true, Theme.SYSTEM, shortcuts)).getMessage();
    assertTrue(message.contains("Nuovo tab") && message.contains("Connessioni"), message);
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

  /**
   * If an update of GhosttyFX adds a shortcut, this test says that it must be reserved.
   */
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
