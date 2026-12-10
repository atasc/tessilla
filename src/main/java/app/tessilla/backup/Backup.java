package app.tessilla.backup;

import app.tessilla.profile.HostProfile;
import app.tessilla.profile.ProfileStore;
import app.tessilla.settings.Settings;
import app.tessilla.settings.SettingsStore;
import app.tessilla.storage.JsonStateFile;
import app.tessilla.storage.PrivateFile;
import app.tessilla.sync.SyncSettings;
import app.tessilla.sync.SyncStore;
import app.tessilla.vault.Vault;
import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static app.tessilla.i18n.Texts.tr;

/**
 * Data of Tessilla in a single file. Each part is optional and has the same format as its own file:
 * preferences, hosts and synchronization are readable, the vault stays encrypted with its master password.
 *
 * @param vault the encrypted file of the vault
 * @param sync  where the preferences are synchronized; the password is in the vault
 */
public record Backup(Optional<Settings> settings, Optional<List<HostProfile>> hosts, Optional<byte[]> vault,
                     Optional<SyncSettings> sync) {

    public static final String EXTENSION = ".tessilla-backup";
    /** Of the backups made by Tessera, the earlier name of the application. */
    public static final String OLD_EXTENSION = ".tessera-backup";

    private static final String TYPE = "tessilla-backup";
    /** Written by Tessera, the earlier name of the application. */
    private static final String OLD_TYPE = "tessera-backup";
    /** Without synchronization, which came later, a backup stays readable by the versions before it. */
    private static final int VERSION = 1;
    private static final int VERSION_WITH_SYNC = 2;
    private static final int MAX_BYTES = 32 * 1024 * 1024;

    private static final JsonMapper JSON = JsonStateFile.JSON;

    /** The versions before the synchronization refuse unknown parts: it is written only when present. */
    private record Contents(String type, int version, JsonNode settings, JsonNode hosts, JsonNode vault,
                            @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode sync) {
    }

    public boolean isEmpty() {
        return settings.isEmpty() && hosts.isEmpty() && vault.isEmpty() && sync.isEmpty();
    }

    /** Saves a file that only its owner can read. Replaces only other backups, never different files. */
    public void save(Path file) throws IOException {
        if (Files.exists(file)) {
            try {
                load(file);
            } catch (IOException e) {
                throw new IOException(tr("backup.notReplaced", file), e);
            }
        }
        var bytes = JSON.writeValueAsBytes(new Contents(TYPE, sync.isPresent() ? VERSION_WITH_SYNC : VERSION,
                settings.map(SettingsStore::format).map(JSON::readTree).orElse(null),
                hosts.map(ProfileStore::format).map(JSON::readTree).orElse(null),
                vault.map(JSON::readTree).orElse(null),
                sync.map(SyncStore::format).map(JSON::readTree).orElse(null)));
        if (bytes.length > MAX_BYTES) {
            throw new IOException(tr("backup.tooLarge"));
        }
        PrivateFile.replace(file, bytes);
    }

    /** Reads and checks every part, except for what is encrypted. */
    public static Backup load(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException(tr("backup.notFile", file));
        }
        byte[] bytes;
        try (var input = Files.newInputStream(file)) {
            bytes = input.readNBytes(MAX_BYTES + 1);
        }
        if (bytes.length > MAX_BYTES) {
            throw new IOException(tr("backup.fileTooLarge", file));
        }
        Contents contents;
        try {
            contents = JSON.readValue(bytes, Contents.class);
        } catch (JacksonException e) {
            throw new IOException(tr("backup.invalid", file), e);
        }
        if (contents == null || !TYPE.equals(contents.type()) && !OLD_TYPE.equals(contents.type())) {
            throw new IOException(tr("backup.notBackup", file));
        }
        if (contents.version() != VERSION && contents.version() != VERSION_WITH_SYNC) {
            throw new IOException(tr("backup.version", file));
        }
        var settings = part(contents.settings());
        var hosts = part(contents.hosts());
        var vault = part(contents.vault());
        var sync = part(contents.sync());
        if (vault.isPresent()) {
            Vault.checkCopy(vault.get());
        }
        var backup = new Backup(
                settings.isPresent() ? Optional.of(SettingsStore.parse(settings.get(), file)) : Optional.empty(),
                hosts.isPresent() ? Optional.of(ProfileStore.parse(hosts.get(), file)) : Optional.empty(),
                vault,
                sync.isPresent() ? Optional.of(SyncStore.parse(sync.get(), file)) : Optional.empty());
        if (backup.isEmpty()) {
            throw new IOException(tr("backup.empty", file));
        }
        return backup;
    }

    private static Optional<byte[]> part(JsonNode node) {
        return node == null || node.isNull() ? Optional.empty() : Optional.of(JSON.writeValueAsBytes(node));
    }
}
