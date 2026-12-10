package app.tessilla.plugin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PluginSettingsTest {

    @TempDir
    Path folder;

    @Test
    void withoutAFileNoPluginIsDisabled() throws IOException {
        assertEquals(Set.of(), PluginSettings.load(folder.resolve("plugins.json")).disabled());
    }

    @Test
    void savesTheDisabledPlugins() throws IOException {
        var file = folder.resolve("plugins.json");
        var settings = PluginSettings.DEFAULT.withDisabled("beta", true).withDisabled("alpha", true)
                .withDisabled("gamma", true).withDisabled("gamma", false);
        settings.save(file);
        assertEquals(new TreeSet<>(Set.of("alpha", "beta")), PluginSettings.load(file).disabled());
    }

    @Test
    void refusesAFileThatIsNotValid() throws IOException {
        var file = Files.writeString(folder.resolve("plugins.json"), "{\"disabled\": [");
        assertThrows(IOException.class, () -> PluginSettings.load(file));
    }
}
