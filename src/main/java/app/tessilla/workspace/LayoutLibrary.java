package app.tessilla.workspace;

import app.tessilla.storage.PrivateFile;
import app.tessilla.storage.UserDirectories;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static app.tessilla.i18n.Texts.tr;

/**
 * The arrangements of tabs that the user saved by name, to open them again with their connections.
 * Unlike the layout of the last session, the user would miss them: a file that cannot be read is
 * reported and never replaced.
 */
public final class LayoutLibrary {

  public static final int MAX_LAYOUTS = 100;
  public static final int MAX_NAME = 80;
  private static final int VERSION = 1;
  private static final long MAX_FILE_BYTES = 4L * 1024 * 1024;

  /**
   * An arrangement and the name the user gave it.
   */
  public record Layout(String name, SavedWorkspace workspace) {

    public Layout {
      name = checkName(name);
      Objects.requireNonNull(workspace);
      if (workspace.tabs() == null || workspace.tabs().isEmpty()) {
        throw new IllegalArgumentException(tr("layoutLibrary.empty"));
      }
    }

    public int tabs() {
      return workspace.tabs().size();
    }

    /**
     * How many terminals and other panes open with it.
     */
    public int panes() {
      return workspace.tabs().stream().mapToInt(tab -> count(tab.root())).sum();
    }

    private static int count(SavedWorkspace.Node node) {
      return node.session() != null ? 1
          : node.children().stream().mapToInt(part -> count(part.node())).sum();
    }
  }

  private record Contents(int version, List<Layout> layouts) {
  }

  private static final JsonMapper JSON = JsonMapper.builder()
      .enable(SerializationFeature.INDENT_OUTPUT)
      .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
      .build();

  private final Path file;

  public LayoutLibrary(Path file) {
    this.file = file;
  }

  /**
   * File in the user's configuration directory.
   */
  public static Path defaultFile() {
    return UserDirectories.config().resolve("layouts.json");
  }

  /**
   * The saved arrangements in the order the user gave them, or none if there is no file.
   *
   * @throws IOException if the file cannot be read or is not valid
   */
  public List<Layout> load() throws IOException {
    if (!Files.exists(file)) {
      return List.of();
    }
    if (Files.size(file) > MAX_FILE_BYTES) {
      throw new IOException(tr("layoutLibrary.invalid", file));
    }
    try {
      var contents = JSON.readValue(Files.readAllBytes(file), Contents.class);
      if (contents == null || contents.version() != VERSION || contents.layouts() == null
          || contents.layouts().size() > MAX_LAYOUTS || contents.layouts().contains(null)) {
        throw new IOException(tr("layoutLibrary.invalid", file));
      }
      checkNames(contents.layouts());
      return List.copyOf(contents.layouts());
    } catch (JacksonException | IllegalArgumentException | NullPointerException e) {
      throw new IOException(tr("layoutLibrary.invalid", file), e);
    }
  }

  /**
   * Replaces the saved arrangements. Fails, and changes nothing, if the file that is there now is
   * not valid: what the user wrote by hand is not lost.
   */
  public void save(List<Layout> layouts) throws IOException {
    if (layouts.size() > MAX_LAYOUTS) {
      throw new IllegalArgumentException(tr("layoutLibrary.tooMany", MAX_LAYOUTS));
    }
    checkNames(layouts);
    load();
    PrivateFile.replace(file, JSON.writeValueAsBytes(new Contents(VERSION, List.copyOf(layouts))));
  }

  /**
   * Adds an arrangement at the end, or puts it in place of the one with the same name.
   */
  public static List<Layout> with(List<Layout> layouts, Layout added) {
    var changed = new ArrayList<>(layouts);
    var index = indexOf(layouts, added.name());
    if (index < 0) {
      changed.add(added);
    } else {
      changed.set(index, added);
    }
    return List.copyOf(changed);
  }

  /**
   * The position of the arrangement with this name, whatever the case of its letters, or -1.
   */
  public static int indexOf(List<Layout> layouts, String name) {
    for (int i = 0; i < layouts.size(); i++) {
      if (layouts.get(i).name().equalsIgnoreCase(name.strip())) {
        return i;
      }
    }
    return -1;
  }

  /**
   * The name without the spaces around it.
   *
   * @throws IllegalArgumentException if it is empty or too long
   */
  public static String checkName(String name) {
    var stripped = name == null ? "" : name.strip();
    if (stripped.isEmpty()) {
      throw new IllegalArgumentException(tr("layoutLibrary.noName"));
    }
    if (stripped.length() > MAX_NAME || stripped.chars().anyMatch(Character::isISOControl)) {
      throw new IllegalArgumentException(tr("layoutLibrary.badName", MAX_NAME));
    }
    return stripped;
  }

  private static void checkNames(List<Layout> layouts) {
    for (int i = 0; i < layouts.size(); i++) {
      if (indexOf(layouts, layouts.get(i).name()) != i) {
        throw new IllegalArgumentException(tr("layoutLibrary.sameName", layouts.get(i).name()));
      }
    }
  }
}
