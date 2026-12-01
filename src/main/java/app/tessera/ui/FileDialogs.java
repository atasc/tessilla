package app.tessera.ui;

import app.tessera.files.Places.Favorites;
import app.tessera.files.RemoteFile;
import app.tessera.files.Transfer.Conflict;

import java.io.IOException;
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

    /** Saves the favorites. */
    @FunctionalInterface
    interface SaveFavorites {
        void save(Favorites favorites) throws IOException;
    }

    /**
     * Lets the user change the favorite folders. If they cannot be saved, the changes are not lost.
     *
     * @param local whether the folders are on this computer
     * @param here  folder that is open, or an empty string
     * @return the folder to open, or empty for none
     */
    Optional<String> editFavorites(Favorites current, boolean local, String here, SaveFavorites save);

    Optional<String> askName(String title, String current);

    boolean confirm(String question, String action);

    /** What to do with files that already exist, or empty to give up. */
    Optional<Conflict> askConflict(String message);
}
