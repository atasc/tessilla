package app.tessilla.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class UserDirectoriesTest {

  @TempDir
  Path base;

  @Test
  void movesTheFolderOfTessera() throws Exception {
    Files.createDirectories(base.resolve("tessera"));
    Files.writeString(base.resolve("tessera/profiles.json"), "{}");

    assertTrue(UserDirectories.moveFromTessera(base));

    assertEquals("{}", Files.readString(base.resolve("tessilla/profiles.json")));
    assertFalse(Files.exists(base.resolve("tessera")));
  }

  @Test
  void neverReplacesTheFolderOfTessilla() throws Exception {
    Files.createDirectories(base.resolve("tessera"));
    Files.writeString(base.resolve("tessera/profiles.json"), "old");
    Files.createDirectories(base.resolve("tessilla"));
    Files.writeString(base.resolve("tessilla/profiles.json"), "new");

    assertFalse(UserDirectories.moveFromTessera(base));

    assertEquals("new", Files.readString(base.resolve("tessilla/profiles.json")));
    assertEquals("old", Files.readString(base.resolve("tessera/profiles.json")));
  }

  @Test
  void doesNothingWithoutTessera() {
    assertFalse(UserDirectories.moveFromTessera(base));
    assertFalse(Files.exists(base.resolve("tessilla")));
  }
}
