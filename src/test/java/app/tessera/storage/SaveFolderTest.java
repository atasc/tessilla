package app.tessera.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class SaveFolderTest {

    @TempDir
    Path directory;

    @Test
    void remembersTheFolderAfterARestart() throws Exception {
        var file = directory.resolve("state/save-folder.json");
        var first = new SaveFolder(file);
        assertEquals(Optional.empty(), first.last());
        var documents = Files.createDirectories(directory.resolve("Documenti con spazi"));
        first.remember(documents.resolve("note.txt"));
        assertEquals(Optional.of(documents), first.last());
        assertEquals(Optional.of(documents), new SaveFolder(file).last());

        var other = Files.createDirectories(directory.resolve("altro"));
        new SaveFolder(file).remember(other.resolve("backup.tessera-backup"));
        assertEquals(Optional.of(other), new SaveFolder(file).last());
    }

    @Test
    void forgetsFoldersThatNoLongerExist() throws Exception {
        var file = directory.resolve("save-folder.json");
        var gone = Files.createDirectories(directory.resolve("gone"));
        new SaveFolder(file).remember(gone.resolve("a.txt"));
        Files.delete(gone);
        assertEquals(Optional.empty(), new SaveFolder(file).last());
    }

    @Test
    void ignoresDamagedFilesAndReplacesThem() throws Exception {
        var file = directory.resolve("save-folder.json");
        for (var damaged : new String[]{"", "nulla", "{\"version\":2,\"folder\":\"/tmp\"}",
                "{\"version\":1,\"folder\":\"relativa\"}", "{\"version\":1}", "{\"version\":1,\"folder\":null}"}) {
            Files.writeString(file, damaged);
            assertEquals(Optional.empty(), new SaveFolder(file).last(), damaged);
        }
        var folder = Files.createDirectories(directory.resolve("ok"));
        new SaveFolder(file).remember(folder.resolve("x"));
        assertEquals(Optional.of(folder), new SaveFolder(file).last());
    }

    @Test
    void withoutAFileItRemembersOnlyWhileRunning() throws Exception {
        var folder = Files.createDirectories(directory.resolve("cartella"));
        var memory = new SaveFolder(null);
        memory.remember(folder.resolve("x"));
        assertEquals(Optional.of(folder), memory.last());
        try (var files = Files.list(directory)) {
            assertFalse(files.anyMatch(path -> path.toString().endsWith(".json")));
        }
    }
}
