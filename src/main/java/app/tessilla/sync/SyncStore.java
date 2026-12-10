package app.tessilla.sync;

import app.tessilla.settings.Settings;
import app.tessilla.settings.SettingsStore;
import app.tessilla.storage.JsonStateFile;
import app.tessilla.storage.PrivateFile;
import app.tessilla.storage.UserDirectories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

import static app.tessilla.i18n.Texts.tr;

/**
 * Saves how to synchronize, and the last preferences that were the same here and on the server. A
 * configuration that cannot be understood is never overwritten. Without a valid record of the last
 * preferences, different ones are a conflict: nothing is lost.
 */
public final class SyncStore {

    private static final Logger LOG = LoggerFactory.getLogger(SyncStore.class);
    private static final int VERSION = 1;

    private record Config(int version, boolean enabled, String url, String folder, UUID credential,
                          int intervalSeconds) {
    }

    /** @param place file and account: the record is not valid for other ones */
    private record Last(int version, String place, JsonNode settings) {
    }

    private static final JsonMapper JSON = JsonStateFile.JSON;

    private final Path config;
    private final Path last;

    public SyncStore(Path config, Path last) {
        this.config = config;
        this.last = last;
    }

    /** The files in the user's directories. */
    public static SyncStore ofUser() {
        return new SyncStore(UserDirectories.config().resolve("sync.json"),
                UserDirectories.state().resolve("sync-state.json"));
    }

    Optional<SyncSettings> load() throws IOException {
        if (!Files.exists(config)) {
            return Optional.empty();
        }
        return Optional.of(parse(Files.readAllBytes(config), config));
    }

    void save(SyncSettings settings) throws IOException {
        // Fails if the current file is not valid, so nothing the user wrote by hand is lost.
        load();
        PrivateFile.replace(config, format(settings));
    }

    /** The settings as in their file, also used by backups. */
    public static byte[] format(SyncSettings settings) {
        return JSON.writeValueAsBytes(new Config(VERSION, settings.enabled(), settings.url(), settings.folder(),
                settings.credential(), settings.intervalSeconds()));
    }

    /**
     * Reads settings in the format of their file.
     *
     * @param source the file they come from, named in the errors
     */
    public static SyncSettings parse(byte[] json, Path source) throws IOException {
        try {
            var contents = JSON.readValue(json, Config.class);
            if (contents == null || contents.version() != VERSION) {
                throw new IOException(tr("syncStore.version", source));
            }
            return new SyncSettings(contents.enabled(), contents.url(), contents.folder(),
                    contents.credential(), contents.intervalSeconds());
        } catch (JacksonException | IllegalArgumentException | NullPointerException e) {
            throw new IOException(tr("syncStore.invalid", source), e);
        }
    }

    /** Forgets everything on this computer. The file on the server stays. */
    void remove() throws IOException {
        load();
        Files.deleteIfExists(config);
        Files.deleteIfExists(last);
    }

    /** The last preferences that were the same here and in a place, if they are known. */
    Optional<Settings> last(String place) {
        if (!Files.exists(last)) {
            return Optional.empty();
        }
        try {
            var contents = JSON.readValue(Files.readAllBytes(last), Last.class);
            if (contents == null || contents.version() != VERSION || !place.equals(contents.place())) {
                return Optional.empty();
            }
            return Optional.of(SettingsStore.parse(JSON.writeValueAsBytes(contents.settings()), last));
        } catch (IOException | JacksonException e) {
            LOG.warn("Ignoring the last synchronized preferences: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    void setLast(String place, Settings settings) throws IOException {
        PrivateFile.replace(last, JSON.writeValueAsBytes(
                new Last(VERSION, place, JSON.readTree(SettingsStore.format(settings)))));
    }

    /** Where {@link #backUp} saves. */
    public Path backupFile() {
        return last.resolveSibling("settings-before-sync.json");
    }

    void backUp(Settings settings) throws IOException {
        PrivateFile.replace(backupFile(), SettingsStore.format(settings));
    }
}
