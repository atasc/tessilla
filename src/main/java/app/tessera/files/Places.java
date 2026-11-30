package app.tessera.files;

import app.tessera.storage.PrivateFile;
import app.tessera.storage.UserDirectories;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.UnaryOperator;

/**
 * Favorite folders, and the last local folder used with each host. The file is read for each
 * operation, so several windows can use it. A file that cannot be understood is never overwritten.
 */
public final class Places {

    private static final int VERSION = 1;

    /** @param lastLocal last local folder, or null */
    private record Host(List<String> favorites, String lastLocal) {

        private Host {
            favorites = favorites == null ? List.of() : List.copyOf(favorites);
        }
    }

    private record Contents(int version, List<String> local, Map<String, Host> hosts) {

        private Contents {
            local = local == null ? List.of() : List.copyOf(local);
            hosts = hosts == null ? Map.of() : Map.copyOf(hosts);
        }

        private Host host(String key) {
            return hosts.getOrDefault(key, new Host(List.of(), null));
        }

        private Contents with(String key, Host host) {
            var changed = new TreeMap<>(hosts);
            changed.put(key, host);
            return new Contents(version, local, changed);
        }
    }

    private final JsonMapper json = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    /** Null to remember only until the process ends. */
    private final Path file;
    private Contents memory = new Contents(VERSION, List.of(), Map.of());

    public Places(Path file) {
        this.file = file;
    }

    /** Remembers nothing after the process ends. */
    public static Places inMemory() {
        return new Places(null);
    }

    public static Path defaultFile() {
        return UserDirectories.config().resolve("places.json");
    }

    public List<String> local() throws IOException {
        return load().local();
    }

    public void setLocal(String folder, boolean favorite) throws IOException {
        change(now -> new Contents(VERSION, with(now.local(), folder, favorite), now.hosts()));
    }

    /** @param host key of the kind of session, which stays the same if its address changes */
    public List<String> remote(String host) throws IOException {
        return load().host(host).favorites();
    }

    public void setRemote(String host, String folder, boolean favorite) throws IOException {
        change(now -> now.with(host, new Host(with(now.host(host).favorites(), folder, favorite),
                now.host(host).lastLocal())));
    }

    public Optional<String> lastLocal(String host) throws IOException {
        return Optional.ofNullable(load().host(host).lastLocal());
    }

    public void setLastLocal(String host, String folder) throws IOException {
        change(now -> now.with(host, new Host(now.host(host).favorites(), folder)));
    }

    private static List<String> with(List<String> folders, String folder, boolean favorite) {
        var changed = new ArrayList<>(folders);
        changed.remove(folder);
        if (favorite) {
            changed.add(folder);
        }
        changed.sort(String.CASE_INSENSITIVE_ORDER.thenComparing(String::compareTo));
        return changed;
    }

    private synchronized Contents load() throws IOException {
        if (file == null || !Files.exists(file)) {
            return memory;
        }
        try {
            var contents = json.readValue(Files.readAllBytes(file), Contents.class);
            if (contents == null || contents.version() != VERSION) {
                throw new IOException("Versione delle cartelle preferite non supportata: " + file);
            }
            return contents;
        } catch (JacksonException | NullPointerException e) {
            throw new IOException("Il file delle cartelle preferite non è valido: " + file, e);
        }
    }

    private synchronized void change(UnaryOperator<Contents> change) throws IOException {
        var before = load();
        var after = change.apply(before);
        if (after.equals(before)) {
            return;
        }
        if (file == null) {
            memory = after;
        } else {
            PrivateFile.replace(file, json.writeValueAsBytes(after));
        }
    }
}
