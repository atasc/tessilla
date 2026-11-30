package app.tessera.profile;

import app.tessera.ssh.SshRoute;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Saved hosts. Each change is written to disk before it becomes visible, so a failed save changes
 * nothing. Use on one thread only.
 */
public final class ProfileStore {

    private static final int VERSION = 1;
    private static final Comparator<HostProfile> ORDER = Comparator
            .comparing(HostProfile::group, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(HostProfile::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(HostProfile::id);

    private record Contents(int version, List<HostProfile> hosts) {
    }

    private final JsonMapper json = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private final Path file;
    private List<HostProfile> hosts;

    private ProfileStore(Path file) {
        this.file = file;
    }

    /** File in the user's configuration directory. */
    public static Path defaultFile() {
        var configured = System.getenv("XDG_CONFIG_HOME");
        // The specification says that relative paths must be ignored.
        var base = configured != null && Path.of(configured).isAbsolute()
                ? Path.of(configured)
                : Path.of(System.getProperty("user.home"), ".config");
        return base.resolve("tessera").resolve("profiles.json");
    }

    /** Opens the store. Fails, without touching the file, if its contents cannot be understood. */
    public static ProfileStore open(Path file) throws IOException {
        var store = new ProfileStore(file);
        store.hosts = store.read();
        return store;
    }

    public List<HostProfile> hosts() {
        return hosts;
    }

    public Optional<HostProfile> find(UUID id) {
        return hosts.stream().filter(host -> host.id().equals(id)).findFirst();
    }

    /** Adds a host, or replaces the one with the same ID. */
    public void save(HostProfile profile) throws IOException {
        var changed = new ArrayList<>(hosts);
        changed.removeIf(host -> host.id().equals(profile.id()));
        changed.add(profile);
        replace(changed);
    }

    /** Removes a host, unless other hosts go through it. */
    public void delete(UUID id) throws IOException {
        var users = hosts.stream().filter(host -> id.equals(host.jump())).map(HostProfile::name)
                .collect(Collectors.joining(", "));
        if (!users.isEmpty()) {
            throw new IllegalArgumentException("È il jump host di: " + users);
        }
        replace(hosts.stream().filter(host -> !host.id().equals(id)).toList());
    }

    public SshRoute route(HostProfile profile) {
        return new SshRoute(profile.toSshHost(),
                Optional.ofNullable(profile.jump()).flatMap(this::find).map(HostProfile::toSshHost));
    }

    private void replace(List<HostProfile> changed) throws IOException {
        var sorted = changed.stream().sorted(ORDER).toList();
        validate(sorted);
        write(sorted);
        hosts = sorted;
    }

    private static void validate(List<HostProfile> hosts) {
        var ids = new HashSet<UUID>();
        if (!hosts.stream().map(HostProfile::id).allMatch(ids::add)) {
            throw new IllegalArgumentException("Due host hanno lo stesso identificativo");
        }
        for (var host : hosts) {
            if (host.jump() == null) {
                continue;
            }
            var jump = hosts.stream().filter(other -> other.id().equals(host.jump())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Il jump host di " + host.name() + " non esiste"));
            if (jump.jump() != null) {
                throw new IllegalArgumentException("Si può usare un solo jump host: " + jump.name()
                        + " (usato da " + host.name() + ") ne ha già uno");
            }
        }
    }

    private List<HostProfile> read() throws IOException {
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            var contents = json.readValue(Files.readAllBytes(file), Contents.class);
            if (contents == null || contents.version() != VERSION || contents.hosts() == null) {
                throw new IOException("Versione o formato del file non supportati: " + file);
            }
            validate(contents.hosts());
            return contents.hosts().stream().sorted(ORDER).toList();
        } catch (JacksonException | IllegalArgumentException | NullPointerException e) {
            throw new IOException("Il file dei profili non è valido: " + file, e);
        }
    }

    /** Replaces the file in one step, so a crash leaves either the old contents or the new ones. */
    private void write(List<HostProfile> saved) throws IOException {
        // Replace the target of a symbolic link, not the link itself.
        var target = Files.exists(file) ? file.toRealPath() : file.toAbsolutePath();
        var directory = target.getParent();
        Files.createDirectories(directory,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var temporary = Files.createTempFile(directory, "profiles", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            var bytes = ByteBuffer.wrap(json.writeValueAsBytes(new Contents(VERSION, saved)));
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                while (bytes.hasRemaining()) {
                    channel.write(bytes);
                }
                channel.force(true);
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            try (var parent = FileChannel.open(directory, StandardOpenOption.READ)) {
                parent.force(true);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
