package app.tessilla.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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

    private final JsonStateFile<Contents> state;
    private Path folder;

    /** @param file where the folder is kept, or null to keep it only while Tessilla runs */
    public LastFolder(Path file) {
        state = new JsonStateFile<>(file, Contents.class, MAX_FILE_BYTES, LOG, "the last folder");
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
        // A relative folder is refused: the dialog must not open somewhere that depends on the
        // working directory. Path.of also throws for a name the file system cannot have.
        folder = state.read(contents -> contents.version() == VERSION && contents.folder() != null
                        && Path.of(contents.folder()).isAbsolute())
                .map(contents -> Path.of(contents.folder())).orElse(null);
    }

    private void save() {
        state.write(new Contents(VERSION, folder.toString()));
    }
}
