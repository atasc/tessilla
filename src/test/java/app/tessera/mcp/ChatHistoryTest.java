package app.tessera.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChatHistoryTest {

    @TempDir
    Path directory;

    @Test
    void keepsTheSentMessagesAfterARestart() throws Exception {
        var file = directory.resolve("state/claude-history.json");
        var history = new ChatHistory(file);
        history.add("controlla il disco di dev-5");
        history.add("   ");
        history.add("e di dev-6");
        history.add("controlla il disco di dev-5");
        assertEquals(List.of("e di dev-6", "controlla il disco di dev-5"), history.entries());

        assertEquals(history.entries(), new ChatHistory(file).entries());
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
    }

    @Test
    void forgetsTheOldestMessages() {
        var history = new ChatHistory(null);
        for (int i = 0; i < ChatHistory.MAX_ENTRIES + 5; i++) {
            history.add("messaggio " + i);
        }
        assertEquals(ChatHistory.MAX_ENTRIES, history.entries().size());
        assertEquals("messaggio 5", history.entries().getFirst());
    }

    @Test
    void startsEmptyWhenTheFileIsNotValid() throws Exception {
        var file = directory.resolve("claude-history.json");
        Files.writeString(file, "non è json");
        var history = new ChatHistory(file);
        assertEquals(List.of(), history.entries());
        history.add("di nuovo");
        assertEquals(List.of("di nuovo"), new ChatHistory(file).entries());
    }
}
