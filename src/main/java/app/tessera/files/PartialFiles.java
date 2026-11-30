package app.tessera.files;

import app.tessera.files.Transfer.Direction;
import app.tessera.storage.PrivateFile;
import app.tessera.storage.UserDirectories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Remembers incomplete files, also after a crash, so a later transfer of the same file can continue
 * them. Each one belongs to exactly one version of a file: if the size or the time changes, it is
 * not used. Only one transfer at a time can use it, also among several running copies of Tessera.
 *
 * <p>This list only makes transfers faster. If it is damaged or cannot be saved, they start again.
 */
public final class PartialFiles {

    /** Smaller files are just transferred again. */
    static final long MIN_BYTES = 1024 * 1024;

    private static final Logger LOG = LoggerFactory.getLogger(PartialFiles.class);
    private static final int VERSION = 1;
    private static final int MAX_ENTRIES = 500;
    private static final long MAX_FILE_BYTES = 4 * 1024 * 1024;
    private static final Pattern NAME = Pattern.compile("\\.tessera-[0-9a-f-]{36}\\.part");

    /** Also protects the file from other objects of this process, which the system lock does not. */
    private static final Object MONITOR = new Object();
    /** The files that this process is using now. */
    private static final Set<String> ACTIVE = new HashSet<>();
    private static final long PID = ProcessHandle.current().pid();
    private static final long STARTED = startOf(ProcessHandle.current());

    /**
     * One version of a file, and where it goes.
     *
     * @param host     server, with the user, or an empty string if it is not known
     * @param modified in milliseconds
     */
    record Key(String host, Direction direction, String source, long size, long modified, String target) {

        private boolean sameFiles(Key other) {
            return host.equals(other.host) && direction == other.direction && source.equals(other.source)
                    && target.equals(other.target);
        }
    }

    /** @param temporary full path, beside the target */
    record Partial(Key key, String temporary) {

        private boolean valid() {
            return key != null && key.host() != null && key.direction() != null && key.source() != null
                    && key.target() != null && temporary != null
                    && NAME.matcher(temporary.substring(temporary.lastIndexOf('/') + 1)).matches()
                    && RemoteFiles.parentOf(temporary).equals(RemoteFiles.parentOf(key.target()));
        }
    }

    /**
     * @param found whether an earlier transfer may have written a part of it
     * @param stale incomplete files of other versions, reserved so that they can be removed
     */
    record Claim(Partial partial, boolean found, List<Partial> stale) {
    }

    /** @param pid process that is using it, or 0 */
    private record Entry(Partial partial, long pid, long started) {

        private boolean free() {
            if (pid == PID && started == STARTED) {
                return !ACTIVE.contains(partial.temporary());
            }
            return pid == 0 || ProcessHandle.of(pid).filter(process -> startOf(process) == started).isEmpty();
        }
    }

    private record Contents(int version, List<Entry> entries) {
    }

    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();
    /** Null to remember only until the process ends. */
    private final Path file;
    private List<Entry> memory = List.of();

    public PartialFiles(Path file) {
        this.file = file;
    }

    /** Remembers nothing after the process ends. */
    public static PartialFiles inMemory() {
        return new PartialFiles(null);
    }

    public static Path defaultFile() {
        return UserDirectories.state().resolve("transfers.json");
    }

    static String newName() {
        return ".tessera-" + UUID.randomUUID() + ".part";
    }

    /** Whether a name is one of those given by {@link #newName}. */
    static boolean isPartialName(String name) {
        return NAME.matcher(name).matches();
    }

    /** Reserves the incomplete file of exactly this version, or a new one. */
    Claim claim(Key key) {
        var created = new Partial(key, RemoteFiles.join(RemoteFiles.parentOf(key.target()), newName()));
        if (key.host().isEmpty() || key.size() < MIN_BYTES) {
            return new Claim(created, false, List.of());
        }
        var found = new Partial[1];
        var stale = new ArrayList<Partial>();
        boolean saved = update(entries -> {
            var result = new ArrayList<Entry>();
            for (var entry : entries) {
                var partial = entry.partial();
                if (!partial.key().sameFiles(key) || !entry.free()) {
                    result.add(entry);
                } else if (found[0] == null && partial.key().equals(key)) {
                    found[0] = partial;
                    result.add(used(partial));
                } else {
                    stale.add(partial);
                    result.add(used(partial));
                }
            }
            if (found[0] == null && result.size() < MAX_ENTRIES) {
                result.add(used(created));
            }
            return result;
        });
        if (!saved) {
            // Nobody could find these files later, so this transfer must not use or keep any of them.
            synchronized (MONITOR) {
                ACTIVE.remove(created.temporary());
                stale.forEach(partial -> ACTIVE.remove(partial.temporary()));
                if (found[0] != null) {
                    ACTIVE.remove(found[0].temporary());
                }
            }
            return new Claim(created, false, List.of());
        }
        return new Claim(found[0] == null ? created : found[0], found[0] != null, stale);
    }

    /** Reserves a file that was released, unless another transfer uses it, or it does not exist any more. */
    boolean reserve(Partial partial) {
        var reserved = new boolean[1];
        boolean saved = update(entries -> entries.stream().map(entry -> {
            if (!entry.partial().equals(partial) || !entry.free()) {
                return entry;
            }
            reserved[0] = true;
            return used(partial);
        }).toList());
        return saved && reserved[0];
    }

    /** Whether this file can be found again after its transfer ends. */
    boolean isRemembered(Partial partial) {
        synchronized (MONITOR) {
            return ACTIVE.contains(partial.temporary());
        }
    }

    /** Lets another transfer continue the file. */
    void release(Partial partial) {
        update(entries -> {
            ACTIVE.remove(partial.temporary());
            return entries.stream()
                    .map(entry -> entry.partial().equals(partial) ? new Entry(partial, 0, 0) : entry)
                    .toList();
        });
    }

    /** Forgets a file that was published or deleted. */
    void remove(Partial partial) {
        update(entries -> {
            ACTIVE.remove(partial.temporary());
            return entries.stream().filter(entry -> !entry.partial().equals(partial)).toList();
        });
    }

    /** Must be called inside {@link #update}. */
    private static Entry used(Partial partial) {
        ACTIVE.add(partial.temporary());
        return new Entry(partial, PID, STARTED);
    }

    /** Returns whether the change was saved. */
    private boolean update(UnaryOperator<List<Entry>> change) {
        synchronized (MONITOR) {
            if (file == null) {
                memory = List.copyOf(change.apply(memory));
                return true;
            }
            try {
                Files.createDirectories(file.toAbsolutePath().getParent(),
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
                try (var channel = FileChannel.open(file.resolveSibling(file.getFileName() + ".lock"),
                        Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE),
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                     var _ = channel.lock()) {
                    var before = load();
                    var after = List.copyOf(change.apply(before));
                    if (!after.equals(before)) {
                        PrivateFile.replace(file, json.writeValueAsBytes(new Contents(VERSION, after)));
                    }
                }
                return true;
            } catch (IOException | JacksonException e) {
                LOG.warn("Could not update the list of incomplete transfers: {}", e.getClass().getSimpleName());
                return false;
            }
        }
    }

    private List<Entry> load() {
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                throw new IOException("File too large");
            }
            var contents = json.readValue(Files.readAllBytes(file), Contents.class);
            if (contents == null || contents.version() != VERSION || contents.entries() == null) {
                throw new IOException("Unsupported contents");
            }
            // The paths will be deleted or written, so nothing else may ever be accepted.
            return contents.entries().stream().filter(Objects::nonNull)
                    .filter(entry -> entry.partial() != null && entry.partial().valid()).toList();
        } catch (IOException | JacksonException e) {
            LOG.warn("Ignoring the list of incomplete transfers: {}", e.getClass().getSimpleName());
            return List.of();
        }
    }

    /** Distinguishes a process from a later one with the same number. */
    private static long startOf(ProcessHandle process) {
        return Optional.ofNullable(process).flatMap(handle -> handle.info().startInstant())
                .map(java.time.Instant::toEpochMilli).orElse(0L);
    }
}
