package app.tessilla.profile;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CollapsedGroupsTest {

    @TempDir
    Path directory;

    @Test
    void remembersGroupsThatStillExist() throws Exception {
        var file = directory.resolve("tessilla/host-groups.json");
        var groups = new CollapsedGroups(file);
        assertFalse(groups.contains("Lan"));
        groups.set("Lan", false, List.of("Lan"));
        assertFalse(Files.exists(file), "nothing has changed");

        groups.set("Lan", true, List.of("Lan", "Web"));
        groups.set("WEB", true, List.of("Lan", "Web"));
        var again = new CollapsedGroups(file);
        assertTrue(again.contains("lan") && again.contains("Web"));

        // Lan was deleted, so a new group with that name starts expanded.
        again.set("Web", false, List.of("Web", "Altri"));
        var last = new CollapsedGroups(file);
        assertFalse(last.contains("Lan") || last.contains("Web"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "{", "{}", "{\"version\":2,\"collapsed\":[]}", "{\"version\":1}",
            "{\"version\":1,\"collapsed\":[null]}", "{\"version\":1,\"collapsed\":\"Lan\"}"})
    void replacesDamagedFiles(String contents) throws Exception {
        var file = Files.writeString(directory.resolve("host-groups.json"), contents);
        var groups = new CollapsedGroups(file);
        assertFalse(groups.contains("Lan"));
        groups.set("Lan", true, List.of("Lan"));
        assertTrue(new CollapsedGroups(file).contains("Lan"));
    }

    @Test
    void worksUntilTheEndEvenIfItCannotSave() throws Exception {
        var blocked = Files.writeString(directory.resolve("file"), "");
        var groups = new CollapsedGroups(blocked.resolve("host-groups.json"));
        groups.set("Lan", true, List.of("Lan"));
        assertTrue(groups.contains("Lan"));
        assertEquals("", Files.readString(blocked));
    }
}
