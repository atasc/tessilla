package app.tessilla.files;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class PlacesTest {

  @TempDir
  Path directory;

  @Test
  void keepsFavoritesOfEachHostAndTheLastLocalFolder() throws Exception {
    var file = directory.resolve("tessilla/places.json");
    var first = new Places(file);
    var second = new Places(file);
    first.setLocal("/home/anna/b", true);
    second.setLocal("/home/anna/A", true);
    second.setLocal("/home/anna/b", true);
    assertEquals(List.of("/home/anna/b", "/home/anna/A"), first.local(), "the order must not change");
    first.setRemote("host:1", "/var/www", true);
    second.setLastLocal("host:1", "/home/anna/sito");
    first.setRemote("host:1", "/etc", true);
    assertEquals(List.of("/var/www", "/etc"), second.remote("host:1"));
    assertEquals(List.of(), second.remote("host:2"));
    assertEquals(Optional.of("/home/anna/sito"), new Places(file).lastLocal("host:1"));
    assertEquals(Optional.empty(), first.lastLocal("host:2"));
    second.setRemote("host:1", "/etc", false);
    second.setLocal("/manca", false);
    assertEquals(List.of("/var/www"), new Places(file).remote("host:1"));
  }

  @Test
  void replacesFavoritesOnlyIfNothingElseChangedThem() throws Exception {
    var file = directory.resolve("places.json");
    var places = new Places(file);
    places.setRemote("host:1", "/b", true);
    places.setRemote("host:2", "/solo-due", true);
    places.setLastLocal("host:1", "/home/anna");
    places.setLocal("/locale", true);
    assertFalse(Files.readString(file).contains("shared"), "older versions do not know them");

    var before = places.favorites("host:1");
    var after = new Places.Favorites(List.of("/z", "/b", "/a"), List.of("/var/log", "/etc"));
    places.replace("host:1", before, after);
    assertEquals(after, new Places(file).favorites("host:1"));
    assertEquals(new Places.Favorites(List.of("/solo-due"), after.shared()), places.favorites("host:2"));
    assertEquals(Optional.of("/home/anna"), places.lastLocal("host:1"));
    assertEquals(List.of("/locale"), places.local());
    // The other changes keep the order and the shared favorites.
    places.setRemote("host:1", "/nuova", true);
    places.setLastLocal("host:1", "/tmp");
    places.setLocal("/altra", true);
    assertEquals(new Places.Favorites(List.of("/z", "/b", "/a", "/nuova"), after.shared()),
        places.favorites("host:1"));

    var saved = Files.readString(file);
    assertThrows(FilesException.class, () -> places.replace("host:1", after, before));
    // Also when only the shared ones have changed, through another host.
    assertThrows(FilesException.class, () -> places.replace("host:2",
        new Places.Favorites(List.of("/solo-due"), List.of()), before));
    assertThrows(FilesException.class, () -> places.replaceLocal(List.of("/locale"), List.of()));
    assertEquals(saved, Files.readString(file));
    places.replaceLocal(List.of("/locale", "/altra"), List.of("/altra", "/locale"));
    assertEquals(List.of("/altra", "/locale"), places.local());
    assertEquals(after.shared(), places.favorites("host:3").shared());

    places.replace("host:3", places.favorites("host:3"), new Places.Favorites(List.of(), List.of()));
    assertFalse(Files.readString(file).contains("shared"));
  }

  @Test
  void keepsTheLastRemoteFolderOfEachHost() throws Exception {
    var file = directory.resolve("places.json");
    var places = new Places(file);
    places.setLastLocal("host:1", "/home/anna");
    places.setRemote("host:1", "/var/www", true);
    assertFalse(Files.readString(file).contains("lastRemote"), "older versions do not know it");
    places.setLastRemote("host:1", "/opt/testupload");
    assertEquals(Optional.of("/opt/testupload"), new Places(file).lastRemote("host:1"));
    assertEquals(Optional.empty(), places.lastRemote("host:2"));
    // The other changes keep it, and it keeps the rest.
    places.setLastLocal("host:1", "/tmp");
    places.setRemote("host:1", "/etc", true);
    places.replace("host:1", places.favorites("host:1"), new Places.Favorites(List.of("/etc"), List.of()));
    places.setSite("host:1", WebSite.parse("/var/www", "https://esempio.it"));
    assertEquals(Optional.of("/opt/testupload"), places.lastRemote("host:1"));
    places.setLastRemote("host:1", "/srv");
    var again = new Places(file);
    assertEquals(Optional.of("/srv"), again.lastRemote("host:1"));
    assertEquals(Optional.of("/tmp"), again.lastLocal("host:1"));
    assertEquals(List.of("/etc"), again.remote("host:1"));
    assertTrue(again.site("host:1").isPresent());
  }

  @Test
  void neverOverwritesAFileItCannotRead() throws Exception {
    for (var contents : List.of("", "{", "null", "{\"version\":2}", "{\"version\":1,\"other\":1}",
        "{\"version\":1,\"local\":[null]}", "{\"version\":1,\"shared\":[null]}")) {
      var file = Files.writeString(directory.resolve("places.json"), contents);
      var places = new Places(file);
      assertThrows(IOException.class, places::local, contents);
      assertThrows(IOException.class, () -> places.setLocal("/a", true), contents);
      assertEquals(contents, Files.readString(file));
    }
  }

  @Test
  void canRememberOnlyInMemory() throws Exception {
    var places = Places.inMemory();
    places.setLocal("/a", true);
    assertEquals(List.of("/a"), places.local());
    assertEquals(List.of(), Places.inMemory().local());
  }
}
