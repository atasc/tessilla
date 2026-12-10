package app.tessilla.ui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FolderBarTest {

    @Test
    void listsTheFoldersFromTheRoot() {
        assertEquals(List.of(), FolderBar.chain(""));
        assertEquals(List.of("/"), FolderBar.chain("/"));
        assertEquals(List.of("/", "/var"), FolderBar.chain("/var"));
        assertEquals(List.of("/", "/var", "/var/www", "/var/www/il mio sito"),
                FolderBar.chain("/var/www/il mio sito"));
        assertFalse(FolderBar.hasParent(""));
        assertFalse(FolderBar.hasParent("/"));
        assertTrue(FolderBar.hasParent("/var"));
    }
}
