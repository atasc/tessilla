package app.tessera.workspace;

import app.tessera.storage.PrivateFile;
import app.tessera.storage.UserDirectories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;
import java.util.Set;

/**
 * Saves the layout between sessions. Only the first running instance of Tessera uses the file; for
 * the others, every method does nothing. The layout can be rebuilt by hand, so a damaged file is
 * ignored and replaced.
 */
public final class LayoutStore implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(LayoutStore.class);
    private static final int VERSION = 1;
    private static final long MAX_FILE_BYTES = 1024 * 1024;

    private record Contents(int version, SavedWorkspace workspace) {
    }

    private final JsonMapper json = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();
    private final Path file;
    /** Keeps the lock while it is open. Null if another instance has it. */
    private final FileChannel lock;

    public LayoutStore(Path file) {
        this.file = file;
        lock = acquire(file.resolveSibling(file.getFileName() + ".lock"));
    }

    /** File in the user's state directory. */
    public static Path defaultFile() {
        return UserDirectories.state().resolve("layout.json");
    }

    public boolean isOwner() {
        return lock != null;
    }

    public Optional<SavedWorkspace> load() {
        if (!isOwner() || !Files.exists(file)) {
            return Optional.empty();
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                throw new IOException("File too large");
            }
            var contents = json.readValue(Files.readAllBytes(file), Contents.class);
            if (contents == null || contents.version() != VERSION) {
                throw new IOException("Unsupported version");
            }
            return Optional.ofNullable(contents.workspace());
        } catch (IOException | JacksonException e) {
            LOG.warn("Ignoring the saved layout: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    public void save(SavedWorkspace workspace) {
        if (!isOwner()) {
            return;
        }
        try {
            PrivateFile.replace(file, json.writeValueAsBytes(new Contents(VERSION, workspace)));
        } catch (IOException | JacksonException e) {
            LOG.warn("Could not save the layout", e);
        }
    }

    public void clear() {
        if (!isOwner()) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            LOG.warn("Could not delete the saved layout", e);
        }
    }

    @Override
    public void close() {
        if (lock != null) {
            try {
                lock.close();
            } catch (IOException e) {
                LOG.warn("Could not release the layout", e);
            }
        }
    }

    private static FileChannel acquire(Path lockFile) {
        FileChannel channel = null;
        try {
            Files.createDirectories(lockFile.toAbsolutePath().getParent(),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            channel = FileChannel.open(lockFile, Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            if (channel.tryLock() != null) {
                return channel;
            }
            channel.close();
        } catch (OverlappingFileLockException | IOException e) {
            LOG.info("The layout is not available: {}", e.getClass().getSimpleName());
            if (channel != null) {
                try {
                    channel.close();
                } catch (IOException _) {
                    // Nothing else to release.
                }
            }
        }
        return null;
    }
}
