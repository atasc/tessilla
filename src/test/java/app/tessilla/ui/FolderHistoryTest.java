package app.tessilla.ui;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FolderHistoryTest {

    private final FolderHistory history = new FolderHistory();

    @Test
    void goesBackAndForwardOnlyWhenTheFolderOpens() {
        assertEquals(Optional.empty(), history.back());
        history.opened("");
        history.opened("/home/anna");
        history.opened("/home/anna");
        assertFalse(history.canGoBackProperty().get());
        history.opened("/var");
        history.opened("/var/log");
        assertTrue(history.canGoBackProperty().get());
        assertFalse(history.canGoForwardProperty().get());

        assertEquals(Optional.of("/var"), history.back());
        // Asking is not enough: nothing changes until the folder is open.
        assertFalse(history.canGoForwardProperty().get());
        history.opened("/var");
        assertTrue(history.canGoForwardProperty().get());
        assertEquals(Optional.of("/home/anna"), history.back());
        history.opened("/home/anna");
        assertFalse(history.canGoBackProperty().get());

        // A folder that could not be opened, then another one: a new way from the current folder.
        assertEquals(Optional.of("/var"), history.forward());
        history.opened("/tmp");
        assertFalse(history.canGoForwardProperty().get());
        assertEquals(Optional.of("/home/anna"), history.back());
        history.opened("/home/anna");
        assertEquals(Optional.of("/tmp"), history.forward());
    }

    @Test
    void forgetsTheOldestFolders() {
        for (int i = 0; i <= FolderHistory.MAX; i++) {
            history.opened("/" + i);
        }
        for (int i = FolderHistory.MAX - 1; i > 0; i--) {
            assertEquals(Optional.of("/" + i), history.back());
            history.opened("/" + i);
        }
        assertEquals(Optional.empty(), history.back());
    }
}
