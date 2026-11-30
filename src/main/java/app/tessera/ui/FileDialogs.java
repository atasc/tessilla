package app.tessera.ui;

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

    Optional<String> askName(String title, String current);

    boolean confirm(String question, String action);

    /** What to do with files that already exist, or empty to give up. */
    Optional<Conflict> askConflict(String message);
}
