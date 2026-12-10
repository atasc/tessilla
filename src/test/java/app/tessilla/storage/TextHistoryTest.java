package app.tessilla.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TextHistoryTest {

    @TempDir
    Path directory;

    @Test
    void keepsTheSentMessagesAfterARestart() throws Exception {
        var file = directory.resolve("state/claude-history.json");
        var history = new TextHistory(file, "the texts of the test");
        history.add("controlla il disco di dev-5");
        history.add("   ");
        history.add("e di dev-6");
        history.add("controlla il disco di dev-5");
        assertEquals(List.of("e di dev-6", "controlla il disco di dev-5"), history.entries());

        assertEquals(history.entries(), new TextHistory(file, "the texts of the test").entries());
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
    }

    @Test
    void forgetsTheOldestMessages() {
        var history = new TextHistory(null, "the texts of the test");
        for (int i = 0; i < TextHistory.MAX_ENTRIES + 5; i++) {
            history.add("messaggio " + i);
        }
        assertEquals(TextHistory.MAX_ENTRIES, history.entries().size());
        assertEquals("messaggio 5", history.entries().getFirst());
    }

    @Test
    void startsEmptyWhenTheFileIsNotValid() throws Exception {
        var file = directory.resolve("claude-history.json");
        Files.writeString(file, "non è json");
        var history = new TextHistory(file, "the texts of the test");
        assertEquals(List.of(), history.entries());
        history.add("di nuovo");
        assertEquals(List.of("di nuovo"), new TextHistory(file, "the texts of the test").entries());
    }
}
