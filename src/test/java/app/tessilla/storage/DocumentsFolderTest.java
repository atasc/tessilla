package app.tessilla.storage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DocumentsFolderTest {

    @TempDir
    Path home;

    private Path documents;
    private Path file;

    @BeforeEach
    void setUp() throws Exception {
        documents = Files.createDirectory(home.resolve("I miei documenti"));
        file = Files.createDirectory(home.resolve(".config")).resolve("user-dirs.dirs");
    }

    @Test
    void readsTheFileOfTheDesktop() throws Exception {
        Files.writeString(file, """
                # XDG_DOCUMENTS_DIR="$HOME/commento"
                XDG_DESKTOP_DIR="$HOME/Scrivania"
                XDG_DOCUMENTS_DIR="$HOME/vecchia"
                XDG_DOCUMENTS_DIR="$HOME/I miei documenti"
                """);
        assertEquals(documents, DocumentsFolder.find(Map.of(), home));
        Files.writeString(file, "XDG_DOCUMENTS_DIR=\"" + documents + "\"\n");
        assertEquals(documents, DocumentsFolder.find(Map.of(), home));

        var special = Files.createDirectory(home.resolve("costo $5"));
        Files.writeString(file, "XDG_DOCUMENTS_DIR=\"$HOME/costo \\$5\"\n");
        assertEquals(special, DocumentsFolder.find(Map.of(), home));
    }

    @Test
    void theEnvironmentComesFirst() throws Exception {
        var other = Files.createDirectory(home.resolve("altra"));
        Files.writeString(file, "XDG_DOCUMENTS_DIR=\"$HOME/I miei documenti\"\n");
        assertEquals(other, DocumentsFolder.find(Map.of("XDG_DOCUMENTS_DIR", other.toString()), home));
        assertEquals(other, DocumentsFolder.find(Map.of("XDG_DOCUMENTS_DIR", "$HOME/altra"), home));
        assertEquals(documents, DocumentsFolder.find(Map.of("XDG_DOCUMENTS_DIR", "relativa"), home));
        assertEquals(documents, DocumentsFolder.find(Map.of("XDG_DOCUMENTS_DIR", home + "/manca"), home));

        Files.writeString(other.resolve("user-dirs.dirs"), "XDG_DOCUMENTS_DIR=\"$HOME/altra\"\n");
        assertEquals(other, DocumentsFolder.find(Map.of("XDG_CONFIG_HOME", other.toString()), home));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "XDG_DOCUMENTS_DIR=\"$HOME/\"", "XDG_DOCUMENTS_DIR=\"$HOME/manca\"",
            "XDG_DOCUMENTS_DIR=\"relativa\"", "XDG_DOCUMENTS_DIR=$HOME", "XDG_DOCUMENTS_DIR=\"/a\0b\""})
    void otherwiseUsesTheHomeFolder(String text) throws Exception {
        assertEquals(home, DocumentsFolder.find(Map.of(), home));
        Files.writeString(file, text);
        assertEquals(home, DocumentsFolder.find(Map.of(), home));
    }
}
