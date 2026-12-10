package app.tessilla.files;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileNamesTest {

    @TempDir
    Path directory;

    @Test
    void theShellNeverInterpretsNames() throws Exception {
        var names = List.of("/a/b.txt", "/due  spazi", "/l'apice", "/$(touch colpito)", "/`id`", "/*", "~", "/a;b",
                "/città 🚀", "/a\\b", "!!", "#x", "=ls");
        var process = new ProcessBuilder("sh", "-c", "printf '%s\\n' " + FileNames.forShell(names))
                .directory(directory.toFile()).start();
        assertEquals(String.join("\n", names) + "\n", new String(process.getInputStream().readAllBytes()));
        assertEquals(0, process.waitFor());
        assertFalse(Files.exists(directory.resolve("colpito")));
        assertEquals("/a/b.txt '/due  spazi'", FileNames.forShell(names.subList(0, 2)));
        for (var bad : List.of("/a\nid", "/a\rid", "/a\u0003", "/a\u001b[A", "/a\u0085", "/a\tb")) {
            assertThrows(FilesException.class, () -> FileNames.forShell(List.of("/b", bad)));
            assertThrows(FilesException.class, () -> FileNames.lines(List.of("/b", bad)));
        }
    }

    @Test
    void makesUrls() throws Exception {
        assertEquals("/a%20b/citt%C3%A0%3F%23%25/~x", FileNames.encodePath("/a b/città?#%/~x"));
        assertEquals("a%40b%2Fc", FileNames.encode("a@b/c"));
        var site = WebSite.parse(" /var/www/ ", "https://esempio.it:8443/base/ ");
        assertEquals("https://esempio.it:8443/base/a%20b.html", site.url(file("/var/www/a b.html", false)));
        assertEquals("https://esempio.it:8443/base/foto/", site.url(file("/var/www/foto", true)));
        assertThrows(FilesException.class, () -> site.url(file("/var/www2/a", false)));
        assertEquals("http://x/etc", WebSite.parse("/", "http://x").url(file("/etc", false)));
        for (var bad : List.of("esempio.it", "ftp://esempio.it", "https://", "https://io:segreta@esempio.it",
                "https://esempio.it/?a=1", "https://esempio.it/#a", "javascript:alert(1)")) {
            assertThrows(IllegalArgumentException.class, () -> WebSite.parse("/var/www", bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> WebSite.parse("www", "http://x"));
    }

    @Test
    void remembersTheSiteOnlyIfThereIsOne() throws Exception {
        var file = directory.resolve("places.json");
        var places = new Places(file);
        places.setLastLocal("host:1", "/home/anna");
        assertFalse(Files.readString(file).contains("site"), "older versions do not know it");
        var site = WebSite.parse("/var/www", "https://esempio.it");
        places.setSite("host:1", site);
        places.setRemote("host:1", "/etc", true);
        places.setLastLocal("host:1", "/home/anna/b");
        places.replace("host:1", places.favorites("host:1"), new Places.Favorites(List.of("/a"), List.of()));
        assertEquals(Optional.of(site), new Places(file).site("host:1"));
        assertEquals(Optional.empty(), places.site("host:2"));
        assertEquals(Optional.of("/home/anna/b"), places.lastLocal("host:1"));
    }

    @Test
    void previewsEveryRename() {
        var all = List.of("a-1.txt", "a-2.txt", "b-1.txt", "altro");
        var some = all.subList(0, 2);
        assertEquals(List.of(new BatchRename.Change("a-1.txt", "c-1.txt", ""),
                new BatchRename.Change("a-2.txt", "c-2.txt", "")),
                new BatchRename("a", "c", false, false).preview(some, all));
        assertEquals("Esiste già", new BatchRename("a", "b", false, false).preview(some, all).getFirst().problem());
        assertEquals("Più file avrebbero questo nome",
                new BatchRename("\\d", "", true, false).preview(some, all).getFirst().problem());
        assertEquals("Nome non valido", new BatchRename("-", "/", false, false).preview(some, all).getFirst().problem());
        assertEquals("1-a.txt",
                new BatchRename("(a)-(\\d)", "$2-$1", true, false).preview(some, all).getFirst().after());
        // Without an expression, nothing is special.
        assertEquals("a-1$1txt", new BatchRename(".", "$1", false, false).preview(some, all).getFirst().after());
        assertEquals("x-1.txt", new BatchRename("A", "x", false, true).preview(some, all).getFirst().after());
        assertFalse(new BatchRename("", "x", true, false).preview(some, all).getFirst().changes());
        for (var bad : List.of(new BatchRename("(", "", true, false), new BatchRename("a", "$5", true, false),
                new BatchRename("a", "\\", true, false), new BatchRename("a", "${x", true, false))) {
            assertThrows(IllegalArgumentException.class, () -> bad.preview(some, all));
        }
    }

    @Test
    void namesCopies() {
        assertEquals("nota (copia).txt", Destinations.copyName("nota.txt", Set.of()));
        assertEquals("nota (copia 3).txt",
                Destinations.copyName("nota.txt", Set.of("nota (copia).txt", "nota (copia 2).txt")));
        assertEquals(".bashrc (copia)", Destinations.copyName(".bashrc", Set.of()));
    }

    /** Copies left by another process must go away, but not those it is still using. */
    @Test
    void temporaryFoldersArePrivateAndDeleted() throws Exception {
        var root = directory.resolve("cache/appunti");
        var ended = new ProcessBuilder("true").start();
        ended.waitFor();
        var abandoned = Files.createDirectories(root.resolve(ended.pid() + "-" + UUID.randomUUID() + "/x"));
        var outside = Files.writeString(directory.resolve("fuori"), "non toccare");
        Files.createSymbolicLink(abandoned.resolve("link"), outside);
        Files.setPosixFilePermissions(abandoned, PosixFilePermissions.fromString("r-x------"));
        var other = new Scratch(root);
        var inUse = other.create();
        var unrelated = Files.createDirectory(root.resolve("altro"));

        try (var scratch = new Scratch(root)) {
            var own = scratch.create();
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(own)));
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(own.getParent())));
            assertFalse(Files.exists(abandoned));
            assertTrue(Files.exists(inUse));
            Files.writeString(own.resolve("a"), "segreto");
            scratch.close();
            assertFalse(Files.exists(own));
        }
        assertTrue(Files.exists(inUse));
        assertTrue(Files.exists(unrelated));
        assertEquals("non toccare", Files.readString(outside));
        other.close();
        assertFalse(Files.exists(inUse));
    }

    private static RemoteFile file(String path, boolean folder) {
        return new RemoteFile(path.substring(path.lastIndexOf('/') + 1), path, folder, false, !folder, 0,
                Instant.EPOCH, 0644, "");
    }
}
