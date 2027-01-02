package app.tessilla.settings;

import app.tessilla.i18n.Language;
import app.tessilla.storage.PrivateFile;
import app.tessilla.storage.UserDirectories;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static app.tessilla.i18n.Texts.tr;

/**
 * Loads and saves the preferences. A file that cannot be understood is never overwritten.
 */
public final class SettingsStore {

  private static final int VERSION = 1;
  /**
   * Saved for a command whose shortcut was removed by the user.
   */
  private static final String NONE = "";
  /**
   * Commands of Tessilla that became commands of plugins, by their old names.
   */
  private static final Map<String, String> RENAMED = Map.of("CLAUDE", "assistant.toggle");

  /**
   * Only the shortcuts that differ from the default ones are saved, so new defaults take effect.
   */
  private record Contents(int version, String fontFamily, int fontSize, int lockMinutes, boolean restoreLayout,
                          Theme theme, ColorSettings colors, Map<String, String> shortcuts, int transfers,
                          Language language, boolean confirmClose, EditorSettings editors,
                          boolean checkUpdates, boolean nativeWindow, boolean desktopNotices) {
  }

  private static final JsonMapper JSON = JsonMapper.builder()
      .enable(SerializationFeature.INDENT_OUTPUT)
      .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
      .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
      .build();
  private final Path file;

  public SettingsStore(Path file) {
    this.file = file;
  }

  /**
   * File in the user's configuration directory.
   */
  public static Path defaultFile() {
    return UserDirectories.config().resolve("settings.json");
  }

  /**
   * Returns the saved preferences, or the default ones if there is no file.
   */
  public Settings load() throws IOException {
    if (!Files.exists(file)) {
      return Settings.defaults();
    }
    return parse(Files.readAllBytes(file), file);
  }

  /**
   * @param source file that contains the preferences, for the messages
   */
  public static Settings parse(byte[] text, Path source) throws IOException {
    try {
      var tree = JSON.readTree(text);
      if (tree instanceof ObjectNode object) {
        // Files saved before these existed.
        if (!object.has("theme")) {
          object.put("theme", Settings.DEFAULT.theme().name());
        }
        if (!object.has("colors")) {
          object.set("colors", JSON.valueToTree(ColorSettings.DEFAULT));
        }
        if (!object.has("transfers")) {
          object.put("transfers", Settings.DEFAULT_TRANSFERS);
        }
        if (!object.has("language")) {
          // Tessilla was only in Italian: an update must not change the language.
          object.put("language", Language.ITALIAN.name());
        }
        if (!object.has("confirmClose")) {
          object.put("confirmClose", true);
        }
        if (!object.has("checkUpdates")) {
          object.put("checkUpdates", true);
        }
        if (object.has("tabsInTitleBar")) {
          // Its name for a few days, with the opposite meaning.
          boolean tabs = object.get("tabsInTitleBar").asBoolean();
          object.remove("tabsInTitleBar");
          object.put("nativeWindow", !tabs);
        }
        if (!object.has("nativeWindow")) {
          object.put("nativeWindow", true);
        }
        if (!object.has("desktopNotices")) {
          object.put("desktopNotices", true);
        }
        if (!object.has("editors")) {
          object.set("editors", JSON.valueToTree(EditorSettings.DEFAULT));
        }
      }
      var contents = JSON.treeToValue(tree, Contents.class);
      if (contents == null || contents.version() != VERSION) {
        throw new IOException(tr("settingsStore.version", source));
      }
      return new Settings(contents.fontFamily(), contents.fontSize(), contents.lockMinutes(),
          contents.restoreLayout(), contents.theme(),
          contents.colors(), readShortcuts(contents.shortcuts()), contents.transfers(),
          contents.language(), contents.confirmClose(), contents.editors(), contents.checkUpdates(),
          contents.nativeWindow(), contents.desktopNotices());
    } catch (JacksonException | IllegalArgumentException | NullPointerException e) {
      throw new IOException(tr("settingsStore.invalid", source), e);
    }
  }

  public void save(Settings settings) throws IOException {
    // Fails if the current file is not valid, so nothing the user wrote by hand is lost.
    load();
    var unknown = unknownShortcuts();
    if (unknown.isEmpty()) {
      PrivateFile.replace(file, format(settings));
    } else {
      var shortcuts = new TreeMap<>(unknown);
      shortcuts.putAll(writeShortcuts(settings.shortcuts()));
      PrivateFile.replace(file, format(settings, shortcuts));
    }
  }

  /**
   * The preferences as they are saved.
   */
  public static byte[] format(Settings settings) {
    return format(settings, writeShortcuts(settings.shortcuts()));
  }

  private static byte[] format(Settings settings, Map<String, String> shortcuts) {
    return JSON.writeValueAsBytes(new Contents(VERSION, settings.fontFamily(),
        settings.fontSize(), settings.lockMinutes(), settings.restoreLayout(), settings.theme(),
        settings.colors(), shortcuts, settings.transfers(),
        settings.language(), settings.confirmClose(), settings.editors(), settings.checkUpdates(),
        settings.nativeWindow(), settings.desktopNotices()));
  }

  /**
   * A shortcut chosen by the user wins over a default one. Otherwise, a command added by a new
   * version could make the file invalid. The commands of plugins that are not loaded are left out
   * here, and kept in the file by {@link #save}.
   */
  private static Map<Command, Shortcut> readShortcuts(Map<String, String> saved) {
    var changed = new TreeMap<Command, String>();
    saved.forEach((savedName, text) -> {
      var name = RENAMED.getOrDefault(savedName, savedName);
      var command = Command.find(name);
      if (command.isPresent()) {
        changed.put(command.get(), text);
      } else if (name.indexOf('.') < 0) {
        // Not the command of a plugin: the file is wrong.
        throw new IllegalArgumentException("No command named " + name);
      }
    });
    var shortcuts = new TreeMap<>(Settings.defaultShortcuts());
    changed.forEach((command, text) -> {
      if (text.equals(NONE)) {
        shortcuts.remove(command);
      } else {
        shortcuts.put(command, Shortcut.parse(text));
      }
    });
    var chosen = changed.keySet().stream().map(shortcuts::get)
        .filter(Objects::nonNull).collect(Collectors.toSet());
    shortcuts.entrySet().removeIf(entry ->
        !changed.containsKey(entry.getKey()) && chosen.contains(entry.getValue()));
    return shortcuts;
  }

  private static Map<String, String> writeShortcuts(Map<Command, Shortcut> shortcuts) {
    var changed = new TreeMap<String, String>();
    for (var command : Command.values()) {
      var shortcut = shortcuts.get(command);
      if (shortcut == null) {
        if (command.defaultShortcut() != null) {
          changed.put(command.name(), NONE);
        }
      } else if (!shortcut.equals(command.defaultShortcut())) {
        changed.put(command.name(), shortcut.toString());
      }
    }
    return changed;
  }

  /**
   * The shortcuts in the file of commands that are not known now, because their plugin is not loaded.
   */
  private Map<String, String> unknownShortcuts() throws IOException {
    var unknown = new TreeMap<String, String>();
    if (Files.exists(file)
        && JSON.readTree(Files.readAllBytes(file)).get("shortcuts") instanceof ObjectNode saved) {
      for (var entry : saved.properties()) {
        var name = RENAMED.getOrDefault(entry.getKey(), entry.getKey());
        if (Command.find(name).isEmpty() && entry.getValue().isString()) {
          unknown.put(name, entry.getValue().asString());
        }
      }
    }
    return unknown;
  }
}
