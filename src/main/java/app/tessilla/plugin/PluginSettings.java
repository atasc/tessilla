package app.tessilla.plugin;

import app.tessilla.storage.PrivateFile;
import app.tessilla.storage.UserDirectories;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

import static app.tessilla.i18n.Texts.tr;

/**
 * Which plugins the user turned off. Read when Tessilla starts: a change takes effect at the next one.
 *
 * @param disabled the ids of the plugins
 */
public record PluginSettings(SortedSet<String> disabled) {

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    public static final PluginSettings DEFAULT = new PluginSettings(new TreeSet<>());

    public PluginSettings {
        disabled = Collections.unmodifiableSortedSet(new TreeSet<>(disabled == null ? Set.of() : disabled));
    }

    public PluginSettings withDisabled(String id, boolean off) {
        var changed = new TreeSet<>(disabled);
        if (off) {
            changed.add(id);
        } else {
            changed.remove(id);
        }
        return new PluginSettings(changed);
    }

    public static Path defaultFile() {
        return UserDirectories.config().resolve("plugins.json");
    }

    /** The saved settings, or the default ones if there are none. */
    public static PluginSettings load(Path file) throws IOException {
        if (!Files.exists(file)) {
            return DEFAULT;
        }
        try {
            var settings = JSON.readValue(Files.readAllBytes(file), PluginSettings.class);
            if (settings == null) {
                throw new IOException(tr("plugins.invalidSettings", file));
            }
            return settings;
        } catch (JacksonException e) {
            throw new IOException(tr("plugins.invalidSettings", file), e);
        }
    }

    public void save(Path file) throws IOException {
        PrivateFile.replace(file, JSON.writeValueAsBytes(this));
    }
}
