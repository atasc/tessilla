package app.tessilla.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class LastFolderTest {

    @TempDir
    Path directory;

    @Test
    void remembersTheFolderAfterARestart() throws Exception {
        var file = directory.resolve("state/last-folder.json");
        var first = new LastFolder(file);
        assertEquals(Optional.empty(), first.last());
        var documents = Files.createDirectories(directory.resolve("Documenti con spazi"));
        first.rememberFile(documents.resolve("note.txt"));
        assertEquals(Optional.of(documents), first.last());
        assertEquals(Optional.of(documents), new LastFolder(file).last());

        var other = Files.createDirectories(directory.resolve("altro"));
        new LastFolder(file).rememberFile(other.resolve("backup.tessilla-backup"));
        assertEquals(Optional.of(other), new LastFolder(file).last());
    }

    @Test
    void remembersChosenFoldersThemselves() throws Exception {
        var file = directory.resolve("last-folder.json");
        var target = Files.createDirectories(directory.resolve("Scaricati/progetto"));
        new LastFolder(file).rememberFolder(target);
        assertEquals(Optional.of(target), new LastFolder(file).last());
        new LastFolder(file).rememberFile(target.resolve("aperto.yaml"));
        assertEquals(Optional.of(target), new LastFolder(file).last());
    }

    @Test
    void forgetsFoldersThatNoLongerExist() throws Exception {
        var file = directory.resolve("last-folder.json");
        var gone = Files.createDirectories(directory.resolve("gone"));
        new LastFolder(file).rememberFile(gone.resolve("a.txt"));
        Files.delete(gone);
        assertEquals(Optional.empty(), new LastFolder(file).last());
    }

    @Test
    void ignoresDamagedFilesAndReplacesThem() throws Exception {
        var file = directory.resolve("last-folder.json");
        for (var damaged : new String[]{"", "nulla", "{\"version\":2,\"folder\":\"/tmp\"}",
                "{\"version\":1,\"folder\":\"relativa\"}", "{\"version\":1}", "{\"version\":1,\"folder\":null}"}) {
            Files.writeString(file, damaged);
            assertEquals(Optional.empty(), new LastFolder(file).last(), damaged);
        }
        var folder = Files.createDirectories(directory.resolve("ok"));
        new LastFolder(file).rememberFile(folder.resolve("x"));
        assertEquals(Optional.of(folder), new LastFolder(file).last());
    }

    @Test
    void withoutAFileItRemembersOnlyWhileRunning() throws Exception {
        var folder = Files.createDirectories(directory.resolve("cartella"));
        var memory = new LastFolder(null);
        memory.rememberFile(folder.resolve("x"));
        assertEquals(Optional.of(folder), memory.last());
        try (var files = Files.list(directory)) {
            assertFalse(files.anyMatch(path -> path.toString().endsWith(".json")));
        }
    }
}
