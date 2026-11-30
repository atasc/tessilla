package app.tessera.ui;

import app.tessera.files.RemoteFile;
import app.tessera.files.Transfer.Conflict;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** Questions that the file pane asks. Every method waits for the user, on the JavaFX thread. */
public interface FileDialogs {

    /** Files to upload, or an empty list. */
    List<Path> chooseFiles();

    /** A local folder, to upload or to download into. */
    Optional<Path> chooseFolder(String title);

    /** Where to save a copy on this computer. Asks before replacing a file. */
    Optional<Path> chooseSaveFile(String name);

    /** Changes to the attributes of some files, or empty to give up. */
    Optional<AttributeChange> askAttributes(List<RemoteFile> files);

    Optional<String> askName(String title, String current);

    boolean confirm(String question, String action);

    /** What to do with files that already exist, or empty to give up. */
    Optional<Conflict> askConflict(String message);
}
