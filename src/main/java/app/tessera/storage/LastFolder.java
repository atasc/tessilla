package app.tessera.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Folder where the user last saved, opened or chose something, where the next file dialog opens,
 * also after a restart.
 * It only saves a few clicks, so a damaged file is ignored and replaced, and a failed save is
 * forgotten when the process ends. Use on one thread only.
 */
public final class LastFolder {

    private static final Logger LOG = LoggerFactory.getLogger(LastFolder.class);
    private static final int VERSION = 1;
    private static final long MAX_FILE_BYTES = 64 * 1024;

    private record Contents(int version, String folder) {
    }

    private final JsonMapper json = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();
    /** Null if the folder is only kept while Tessera runs. */
    private final Path file;
    private Path folder;

    /** @param file where the folder is kept, or null to keep it only while Tessera runs */
    public LastFolder(Path file) {
        this.file = file;
        load();
    }

    /** File in the user's state directory. */
    public static Path defaultFile() {
        return UserDirectories.state().resolve("last-folder.json");
    }

    /** The last folder, if it still exists. */
    public Optional<Path> last() {
        return Optional.ofNullable(folder).filter(Files::isDirectory);
    }

    /** Remembers the folder of a file the user chose to save or open. */
    public void rememberFile(Path chosen) {
        var parent = chosen.toAbsolutePath().getParent();
        if (parent != null) {
            rememberFolder(parent);
        }
    }

    /** Remembers a folder the user chose. */
    public void rememberFolder(Path chosen) {
        var absolute = chosen.toAbsolutePath();
        if (absolute.equals(folder)) {
            return;
        }
        folder = absolute;
        save();
    }

    private void load() {
        if (file == null || !Files.exists(file)) {
            return;
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                throw new IOException("File too large");
            }
            var contents = json.readValue(Files.readAllBytes(file), Contents.class);
            if (contents == null || contents.version() != VERSION || contents.folder() == null) {
                throw new IOException("Unsupported version or contents");
            }
            var saved = Path.of(contents.folder());
            if (!saved.isAbsolute()) {
                throw new IOException("Relative folder");
            }
            folder = saved;
        } catch (IOException | JacksonException | IllegalArgumentException e) {
            LOG.warn("Ignoring the last folder: {}", e.getClass().getSimpleName());
        }
    }

    private void save() {
        if (file == null) {
            return;
        }
        try {
            PrivateFile.replace(file, json.writeValueAsBytes(new Contents(VERSION, folder.toString())));
        } catch (IOException | JacksonException e) {
            LOG.warn("Could not save the last folder: {}", e.getClass().getSimpleName());
        }
    }
}
