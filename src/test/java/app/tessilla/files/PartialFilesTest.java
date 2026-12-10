package app.tessilla.files;

import app.tessilla.files.PartialFiles.Key;
import app.tessilla.files.Transfer.Direction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PartialFilesTest {

    private static final long SIZE = PartialFiles.MIN_BYTES;

    @TempDir
    Path directory;

    private static Key key(String host, long size, long modified, String target) {
        return new Key(host, Direction.UPLOAD, "/qui/file", size, modified, target);
    }

    @Test
    void findsOnlyTheSameVersionAndLetsOneTransferUseIt() throws Exception {
        var file = directory.resolve("state/transfers.json");
        var first = new PartialFiles(file);
        var key = key("anna@host", SIZE, 1, "/là/file");
        var claim = first.claim(key);
        assertFalse(claim.found());
        assertTrue(claim.partial().temporary().startsWith("/là/.tessilla-"));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));

        // Another object, as in another window, must not use a file that is in use.
        var second = new PartialFiles(file);
        var other = second.claim(key);
        assertFalse(other.found());
        assertNotEquals(claim.partial().temporary(), other.partial().temporary());
        assertFalse(second.reserve(claim.partial()));
        second.remove(other.partial());

        first.release(claim.partial());
        for (var different : List.of(key("marco@host", SIZE, 1, "/là/file"), key("anna@host", SIZE, 1, "/là/altro"))) {
            var separate = second.claim(different);
            assertFalse(separate.found());
            assertEquals(List.of(), separate.stale());
            second.remove(separate.partial());
        }
        var again = new PartialFiles(file).claim(key);
        assertTrue(again.found());
        assertEquals(claim.partial(), again.partial());
        first.release(again.partial());

        // A new version of the file: the old part can only be deleted.
        var changed = second.claim(key("anna@host", SIZE, 2, "/là/file"));
        assertFalse(changed.found());
        assertEquals(List.of(claim.partial()), changed.stale());
        assertFalse(first.reserve(claim.partial()), "it is being deleted");
        second.remove(changed.partial());
        second.remove(claim.partial());
        assertTrue(Files.readString(file).contains("\"entries\":[]"));
    }

    @Test
    void remembersNothingForSmallFilesOrUnknownHosts() {
        var file = directory.resolve("transfers.json");
        var partials = new PartialFiles(file);
        for (var key : List.of(key("", SIZE, 1, "/a"), key("anna@host", SIZE - 1, 1, "/a"))) {
            assertFalse(partials.isRemembered(partials.claim(key).partial()));
        }
        assertFalse(Files.exists(file));
    }

    @Test
    void usesFilesLeftByAProcessThatEnded() throws Exception {
        var file = directory.resolve("transfers.json");
        var partials = new PartialFiles(file);
        var key = key("anna@host", SIZE, 1, "/là/file");
        var partial = partials.claim(key).partial();
        var saved = Files.readString(file);
        partials.remove(partial);
        // The same number, but a process that started at another time.
        var text = saved.replaceAll("\"started\":\\d+", "\"started\":12345");
        assertNotEquals(saved, text);
        Files.writeString(file, text);
        assertEquals(partial, partials.claim(key).partial());
        partials.remove(partial);
    }

    /** These paths are written and deleted, so a changed list must not choose them freely. */
    @Test
    void ignoresPathsThatTessillaWouldNeverChoose() throws Exception {
        var file = directory.resolve("transfers.json");
        var partials = new PartialFiles(file);
        var key = key("anna@host", SIZE, 1, "/là/file");
        var partial = partials.claim(key).partial();
        partials.release(partial);
        var saved = Files.readString(file);
        for (var path : List.of("/etc/passwd", "/là/file", "/altrove/" + PartialFiles.newName(),
                "/là/../" + PartialFiles.newName(), partial.temporary() + "x")) {
            Files.writeString(file, saved.replace(partial.temporary(), path));
            var claim = partials.claim(key);
            assertFalse(claim.found(), path);
            assertEquals(List.of(), claim.stale(), path);
            partials.remove(claim.partial());
        }
        for (var damaged : List.of("", "{", "null", "{\"version\":9,\"entries\":[]}", "{\"version\":1}",
                "{\"version\":1,\"entries\":[null,{\"partial\":null,\"pid\":0,\"started\":0}]}")) {
            Files.writeString(file, damaged);
            var claim = partials.claim(key);
            assertFalse(claim.found(), damaged);
            partials.remove(claim.partial());
        }
    }

    @Test
    void keepsNothingIfTheListCannotBeSaved() throws Exception {
        var blocked = Files.writeString(directory.resolve("file"), "");
        var partials = new PartialFiles(blocked.resolve("transfers.json"));
        var claim = partials.claim(key("anna@host", SIZE, 1, "/a"));
        assertFalse(claim.found());
        assertFalse(partials.isRemembered(claim.partial()), "nobody could find it later");
    }
}
