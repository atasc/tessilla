package app.tessilla.storage;

import app.tessilla.storage.UserFolders.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UserFoldersTest {

  @TempDir
  Path home;

  @Test
  void findsTheFoldersOfTheDesktop() throws Exception {
    var downloads = Files.createDirectory(home.resolve("Scaricati"));
    Files.createDirectory(home.resolve("Downloads"));
    var movies = Files.createDirectory(home.resolve("Movies"));
    Files.createDirectory(home.resolve("Music"));
    Files.writeString(Files.createDirectory(home.resolve(".config")).resolve("user-dirs.dirs"), """
        XDG_DOWNLOAD_DIR="$HOME/Scaricati"
        XDG_PICTURES_DIR="$HOME/manca"
        XDG_MUSIC_DIR="$HOME/"
        """);
    assertEquals(Optional.of(downloads), find(Kind.DOWNLOAD));
    // Not configured: the usual name, here the one of macOS.
    assertEquals(Optional.of(movies), find(Kind.VIDEOS));
    assertEquals(Optional.empty(), find(Kind.PICTURES));
    // This is how a desktop says that there is none.
    assertEquals(Optional.empty(), find(Kind.MUSIC));
  }

  private Optional<Path> find(Kind kind) {
    return UserFolders.find(kind, Map.of(), home);
  }
}
