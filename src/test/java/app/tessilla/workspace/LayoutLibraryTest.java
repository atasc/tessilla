package app.tessilla.workspace;

import app.tessilla.layout.PaneId;
import app.tessilla.layout.Side;
import app.tessilla.workspace.LayoutLibrary.Layout;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LayoutLibraryTest {

  @TempDir
  Path directory;

  static SavedWorkspace servers() {
    var workspace = Workspace.EMPTY
        .addTab(new TabId(1), new PaneId(1))
        .splitPane(new PaneId(1), Side.RIGHT, new PaneId(2))
        .splitPane(new PaneId(2), Side.BOTTOM, new PaneId(3))
        .rename(new TabId(1), "web")
        .addTab(new TabId(2), new PaneId(4));
    return SavedWorkspace.of(workspace, pane -> "ssh:host-" + pane.value());
  }

  @Test
  void keepsTheLayoutsInTheirOrder() throws Exception {
    var file = directory.resolve("config/layouts.json");
    var library = new LayoutLibrary(file);
    assertEquals(List.of(), library.load(), "no file yet");

    var web = new Layout("  Web  ", servers());
    assertEquals("Web", web.name());
    assertEquals(2, web.tabs());
    assertEquals(4, web.panes());
    var layouts = LayoutLibrary.with(List.of(), web);
    layouts = LayoutLibrary.with(layouts, new Layout("Database", servers()));
    library.save(layouts);
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
    assertEquals(layouts, library.load());

    // The same name, whatever its case, replaces the layout in its place.
    var replaced = new Layout("web", SavedWorkspace.of(Workspace.EMPTY.addTab(new TabId(9), new PaneId(9)),
        _ -> "local"));
    layouts = LayoutLibrary.with(library.load(), replaced);
    assertEquals(List.of("web", "Database"), layouts.stream().map(Layout::name).toList());
    library.save(layouts);
    var reloaded = library.load();
    assertEquals(1, reloaded.getFirst().panes());
    assertEquals(1, LayoutLibrary.indexOf(reloaded, " DATABASE "));
  }

  @Test
  void refusesNamesAndLayoutsThatCannotBeUsed() {
    assertThrows(IllegalArgumentException.class, () -> new Layout("  ", servers()));
    assertThrows(IllegalArgumentException.class, () -> new Layout("a\nb", servers()));
    assertThrows(IllegalArgumentException.class, () -> new Layout("x".repeat(LayoutLibrary.MAX_NAME + 1), servers()));
    assertThrows(IllegalArgumentException.class, () -> new Layout("Empty", new SavedWorkspace(List.of(), 0)));
    var library = new LayoutLibrary(directory.resolve("layouts.json"));
    var twice = List.of(new Layout("Web", servers()), new Layout("WEB", servers()));
    assertThrows(IllegalArgumentException.class, () -> library.save(twice));
  }

  @Test
  void neverReplacesAFileItCannotRead() throws Exception {
    var file = Files.writeString(directory.resolve("layouts.json"), "{\"version\":1,\"layouts\":[{\"name\":");
    var library = new LayoutLibrary(file);
    assertThrows(IOException.class, library::load);
    assertThrows(IOException.class, () -> library.save(List.of(new Layout("Web", servers()))));
    assertEquals("{\"version\":1,\"layouts\":[{\"name\":", Files.readString(file), "what the user wrote is kept");

    Files.writeString(file, "{\"version\":2,\"layouts\":[]}");
    assertThrows(IOException.class, library::load, "written by a newer version");
  }
}
