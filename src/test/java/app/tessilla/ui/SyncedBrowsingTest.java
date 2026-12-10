package app.tessilla.ui;

import app.tessilla.ui.SyncedBrowsing.Move;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SyncedBrowsingTest {

    @Test
    void repeatsMovesFromRemoteFolders() {
        assertEquals(new Move(0, List.of("a", "b")), SyncedBrowsing.between("/srv", "/srv/a/b"));
        assertEquals(new Move(2, List.of()), SyncedBrowsing.between("/srv/a/b", "/srv"));
        assertEquals(new Move(1, List.of("altra")), SyncedBrowsing.between("/srv/www", "/srv/altra"));
        assertEquals(new Move(2, List.of("etc")), SyncedBrowsing.between("/srv/www/", "/etc"));
        assertEquals(new Move(0, List.of()), SyncedBrowsing.between("/", "/"));

        var local = Path.of("/home/anna/progetto");
        assertEquals(Optional.of(Path.of("/home/anna/progetto/src/main")),
                SyncedBrowsing.apply(local, new Move(0, List.of("src", "main"))));
        assertEquals(Optional.of(Path.of("/home/anna/copia")),
                SyncedBrowsing.apply(local, new Move(1, List.of("copia"))));
        assertEquals(Optional.of(Path.of("/")), SyncedBrowsing.apply(local, new Move(3, List.of())));
        assertEquals(Optional.empty(), SyncedBrowsing.apply(local, new Move(4, List.of())));
        assertEquals(Optional.empty(), SyncedBrowsing.apply(local, new Move(0, List.of("a/b"))));
        assertEquals(Optional.empty(), SyncedBrowsing.apply(local, new Move(0, List.of(".."))));
    }

    @Test
    void repeatsMovesFromLocalFolders() {
        var home = Path.of("/home/anna");
        assertEquals(Optional.of(new Move(0, List.of("sito", "img"))),
                SyncedBrowsing.between(home, home.resolve("sito/img")));
        assertEquals(Optional.of(new Move(1, List.of("luca"))),
                SyncedBrowsing.between(home, Path.of("/home/luca")));
        assertEquals(Optional.of(new Move(2, List.of())), SyncedBrowsing.between(home, Path.of("/")));
        assertEquals(Optional.empty(), SyncedBrowsing.between(home, Path.of("relativo")));

        assertEquals(Optional.of("/var/www/sito/img"),
                SyncedBrowsing.apply("/var/www", new Move(0, List.of("sito", "img"))));
        assertEquals(Optional.of("/var/log"), SyncedBrowsing.apply("/var/www", new Move(1, List.of("log"))));
        assertEquals(Optional.of("/"), SyncedBrowsing.apply("/var/www", new Move(2, List.of())));
        assertEquals(Optional.empty(), SyncedBrowsing.apply("/var/www", new Move(3, List.of())));
        assertEquals(Optional.of("/nome con spazi"), SyncedBrowsing.apply("/", new Move(0, List.of("nome con spazi"))));
        assertEquals(Optional.empty(), SyncedBrowsing.apply("/var", new Move(0, List.of(".."))));
    }
}
