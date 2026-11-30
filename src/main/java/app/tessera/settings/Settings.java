package app.tessera.settings;

import app.tessera.storage.PrivateFile;
import app.tessera.storage.UserDirectories;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Preferences of the user. */
public record Settings(int version, Theme theme) {

    private static final int VERSION = 1;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    public static Settings defaults() {
        return new Settings(VERSION, Theme.SYSTEM);
    }

    /** File in the user's configuration directory. */
    public static Path defaultFile() {
        return UserDirectories.config().resolve("settings.json");
    }

    /** Reads the settings, or the default ones if there is no file. Fails if the file cannot be understood. */
    public static Settings load(Path file) throws IOException {
        if (!Files.exists(file)) {
            return defaults();
        }
        try {
            var settings = JSON.readValue(Files.readAllBytes(file), Settings.class);
            if (settings == null || settings.version() != VERSION || settings.theme() == null) {
                throw new IOException("Versione o formato del file non supportati: " + file);
            }
            return settings;
        } catch (JacksonException e) {
            throw new IOException("Il file delle impostazioni non è valido: " + file, e);
        }
    }

    public Settings withTheme(Theme theme) {
        return new Settings(version, theme);
    }

    public void save(Path file) throws IOException {
        PrivateFile.replace(file, JSON.writeValueAsBytes(this));
    }
}
