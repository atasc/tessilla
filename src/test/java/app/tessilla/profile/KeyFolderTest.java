package app.tessilla.profile;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class KeyFolderTest {

    @TempDir
    Path home;
    private Path ssh;
    private Path keys;

    @BeforeEach
    void createFolders() throws Exception {
        ssh = Files.createDirectory(home.resolve(".ssh"));
        keys = Files.createDirectories(home.resolve("Amazon AWS/2021"));
    }

    @Test
    void startsFromTheFolderOfTheKey() throws Exception {
        var key = Files.createFile(keys.resolve("node.pem"));
        assertEquals(Optional.of(keys), KeyFolder.of(key.toString(), home));
        assertEquals(Optional.of(keys), KeyFolder.of("  " + key + " ", home));
        assertEquals(Optional.of(keys), KeyFolder.of("~/Amazon AWS/2021/node.pem", home));
        assertEquals(Optional.of(keys), KeyFolder.of(keys.resolve("missing.pem").toString(), home));
    }

    @Test
    void acceptsAFolder() {
        assertEquals(Optional.of(keys), KeyFolder.of(keys.toString(), home));
        assertEquals(Optional.of(keys), KeyFolder.of("~/Amazon AWS/2021/", home));
    }

    /** The key may be a link to a file elsewhere: the user knows the folder of the link. */
    @Test
    void doesNotFollowLinksToKeys() throws Exception {
        var key = Files.createFile(keys.resolve("node.pem"));
        var link = Files.createSymbolicLink(ssh.resolve("node"), key);
        assertEquals(Optional.of(ssh), KeyFolder.of(link.toString(), home));
    }

    @Test
    void otherwiseStartsFromTheUsualFolder() throws Exception {
        for (var text : new String[]{"", "  ", "node.pem", "Amazon AWS/2021", "/missing/folder/node.pem", "/a\0b"}) {
            assertEquals(Optional.of(ssh), KeyFolder.of(text, home), text);
        }
        Files.delete(ssh);
        assertEquals(Optional.empty(), KeyFolder.of("", home));
    }
}
