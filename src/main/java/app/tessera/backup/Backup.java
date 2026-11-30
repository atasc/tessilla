package app.tessera.backup;

import app.tessera.profile.HostProfile;
import app.tessera.profile.ProfileStore;
import app.tessera.settings.Settings;
import app.tessera.settings.SettingsStore;
import app.tessera.storage.PrivateFile;
import app.tessera.vault.Vault;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Data of Tessera in a single file. Each part is optional and has the same format as its own file:
 * preferences and hosts are readable, the vault stays encrypted with its master password.
 *
 * @param vault the encrypted file of the vault
 */
public record Backup(Optional<Settings> settings, Optional<List<HostProfile>> hosts, Optional<byte[]> vault) {

    public static final String EXTENSION = ".tessera-backup";

    private static final String TYPE = "tessera-backup";
    private static final int VERSION = 1;
    private static final int MAX_BYTES = 32 * 1024 * 1024;

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    private record Contents(String type, int version, JsonNode settings, JsonNode hosts, JsonNode vault) {
    }

    public boolean isEmpty() {
        return settings.isEmpty() && hosts.isEmpty() && vault.isEmpty();
    }

    /** Saves a file that only its owner can read. Replaces only other backups, never different files. */
    public void save(Path file) throws IOException {
        if (Files.exists(file)) {
            try {
                load(file);
            } catch (IOException e) {
                throw new IOException("Esiste già e non è un backup leggibile, quindi non viene sostituito: "
                        + file, e);
            }
        }
        var bytes = JSON.writeValueAsBytes(new Contents(TYPE, VERSION,
                settings.map(SettingsStore::format).map(JSON::readTree).orElse(null),
                hosts.map(ProfileStore::format).map(JSON::readTree).orElse(null),
                vault.map(JSON::readTree).orElse(null)));
        if (bytes.length > MAX_BYTES) {
            throw new IOException("Il backup è troppo grande");
        }
        PrivateFile.replace(file, bytes);
    }

    /** Reads and checks every part, except for what is encrypted. */
    public static Backup load(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException("Non è un file: " + file);
        }
        byte[] bytes;
        try (var input = Files.newInputStream(file)) {
            bytes = input.readNBytes(MAX_BYTES + 1);
        }
        if (bytes.length > MAX_BYTES) {
            throw new IOException("Il file è troppo grande per essere un backup di Tessera: " + file);
        }
        Contents contents;
        try {
            contents = JSON.readValue(bytes, Contents.class);
        } catch (JacksonException e) {
            throw new IOException("Il file non è un backup di Tessera, oppure è danneggiato: " + file, e);
        }
        if (contents == null || !TYPE.equals(contents.type())) {
            throw new IOException("Il file non è un backup di Tessera: " + file);
        }
        if (contents.version() != VERSION) {
            throw new IOException("Versione del backup non supportata: " + file);
        }
        var settings = part(contents.settings());
        var hosts = part(contents.hosts());
        var vault = part(contents.vault());
        if (vault.isPresent()) {
            Vault.checkCopy(vault.get());
        }
        var backup = new Backup(
                settings.isPresent() ? Optional.of(SettingsStore.parse(settings.get(), file)) : Optional.empty(),
                hosts.isPresent() ? Optional.of(ProfileStore.parse(hosts.get(), file)) : Optional.empty(),
                vault);
        if (backup.isEmpty()) {
            throw new IOException("Il backup è vuoto: " + file);
        }
        return backup;
    }

    private static Optional<byte[]> part(JsonNode node) {
        return node == null || node.isNull() ? Optional.empty() : Optional.of(JSON.writeValueAsBytes(node));
    }
}
