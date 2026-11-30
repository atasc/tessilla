package app.tessera.settings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SettingsTest {

    @TempDir
    Path directory;

    @Test
    void followsTheSystemUntilAThemeIsSaved() throws Exception {
        var file = directory.resolve("tessera/settings.json");
        assertEquals(Theme.SYSTEM, Settings.load(file).theme());
        for (var theme : Theme.values()) {
            Settings.load(file).withTheme(theme).save(file);
            assertEquals(theme, Settings.load(file).theme());
        }
    }

    @Test
    void rejectsFilesItDoesNotUnderstand() throws Exception {
        var file = directory.resolve("settings.json");
        for (var contents : new String[]{"", "null", "{", "{\"version\":2,\"theme\":\"DARK\"}",
                "{\"version\":1}", "{\"version\":1,\"theme\":\"PINK\"}"}) {
            Files.writeString(file, contents);
            assertThrows(IOException.class, () -> Settings.load(file), contents);
        }
    }
}
