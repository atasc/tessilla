package app.tessilla.workspace;

import app.tessilla.storage.OwnerOnly;
import app.tessilla.storage.JsonStateFile;
import app.tessilla.storage.UserDirectories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Saves the layout between sessions. Only the first running instance of Tessilla uses the file; for
 * the others, every method does nothing. The layout can be rebuilt by hand, so a damaged file is
 * ignored and replaced.
 */
public final class LayoutStore implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(LayoutStore.class);
    private static final int VERSION = 3;
    static final int MAX_WINDOWS = 10;
    private static final long MAX_FILE_BYTES = 1024 * 1024;

    private record Contents(int version, List<SavedWorkspace> windows) {
    }

    private final JsonStateFile<Contents> state;
    private final Path file;
    /** Keeps the lock while it is open. Null if another instance has it. */
    private final FileChannel lock;

    public LayoutStore(Path file) {
        this.file = file;
        state = new JsonStateFile<>(file, Contents.class, MAX_FILE_BYTES, LOG, "the saved layout");
        lock = acquire(file.resolveSibling(file.getFileName() + ".lock"));
    }

    /** File in the user's state directory. */
    public static Path defaultFile() {
        return UserDirectories.state().resolve("layout.json");
    }

    public boolean isOwner() {
        return lock != null;
    }

    /** The saved windows, or an empty list. */
    public List<SavedWorkspace> load() {
        if (!isOwner()) {
            return List.of();
        }
        return state.read(contents -> contents.version() == VERSION && contents.windows() != null
                        && contents.windows().stream().noneMatch(Objects::isNull)
                        && contents.windows().size() <= MAX_WINDOWS)
                .map(Contents::windows)
                .orElse(List.of());
    }

    /** Saves the first windows, up to the greatest number that can be loaded. */
    public void save(List<SavedWorkspace> windows) {
        if (isOwner()) {
            state.write(new Contents(VERSION, windows.stream().limit(MAX_WINDOWS).toList()));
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
                    OwnerOnly.directory());
            channel = FileChannel.open(lockFile, Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE),
                    OwnerOnly.file());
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
