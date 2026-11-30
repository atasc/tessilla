package app.tessera.files;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PlacesTest {

    @TempDir
    Path directory;

    @Test
    void keepsFavoritesOfEachHostAndTheLastLocalFolder() throws Exception {
        var file = directory.resolve("tessera/places.json");
        var first = new Places(file);
        var second = new Places(file);
        first.setLocal("/home/anna/b", true);
        second.setLocal("/home/anna/A", true);
        second.setLocal("/home/anna/b", true);
        assertEquals(List.of("/home/anna/A", "/home/anna/b"), first.local());
        first.setRemote("host:1", "/var/www", true);
        second.setLastLocal("host:1", "/home/anna/sito");
        first.setRemote("host:1", "/etc", true);
        assertEquals(List.of("/etc", "/var/www"), second.remote("host:1"));
        assertEquals(List.of(), second.remote("host:2"));
        assertEquals(Optional.of("/home/anna/sito"), new Places(file).lastLocal("host:1"));
        assertEquals(Optional.empty(), first.lastLocal("host:2"));
        second.setRemote("host:1", "/etc", false);
        second.setLocal("/manca", false);
        assertEquals(List.of("/var/www"), new Places(file).remote("host:1"));
    }

    @Test
    void neverOverwritesAFileItCannotRead() throws Exception {
        for (var contents : List.of("", "{", "null", "{\"version\":2}", "{\"version\":1,\"other\":1}",
                "{\"version\":1,\"local\":[null]}")) {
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
