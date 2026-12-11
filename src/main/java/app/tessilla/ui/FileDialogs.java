package app.tessilla.ui;

import app.tessilla.files.BatchRename;
import app.tessilla.files.LocalPrograms.Printers;
import app.tessilla.files.Places.Favorites;
import app.tessilla.files.RemoteFile;
import app.tessilla.files.Transfer.Conflict;
import app.tessilla.files.WebSite;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Questions that the file pane asks. Every method waits for the user, on the JavaFX thread.
 */
public interface FileDialogs {

  /**
   * Files to upload, or an empty list.
   */
  List<Path> chooseFiles();

  /**
   * A local folder, to upload or to download into.
   */
  Optional<Path> chooseFolder(String title);

  /**
   * Where to save a copy on this computer. Asks before replacing a file.
   */
  Optional<Path> chooseSaveFile(String name);

  /**
   * Where to save the text of a terminal. Asks before replacing a file.
   */
  default Optional<Path> chooseOutputFile(String name) {
    return chooseSaveFile(name);
  }

  /**
   * Changes to the attributes of some files, or empty to give up.
   */
  Optional<AttributeChange> askAttributes(List<RemoteFile> files);

  /**
   * Saves the favorites.
   */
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

  /**
   * A text, without spaces around it, or empty to give up.
   */
  Optional<String> askText(String title, String explanation, String initial);

  /**
   * How to rename several files together.
   *
   * @param all every name in the folder
   */
  Optional<BatchRename> askRenames(List<String> names, Collection<String> all);

  /**
   * The web site that a folder belongs to, starting from the last one.
   */
  Optional<WebSite> askWebSite(Optional<WebSite> last);

  /**
   * The printer to use, or empty to print nothing.
   */
  Optional<String> askPrinter(String question, Printers printers);

  /**
   * Shows a text that can be copied.
   */
  void showText(String title, String text);

  /**
   * Asks how long a link must last, among the usual times up to {@code longest}.
   */
  Optional<java.time.Duration> askLinkTime(java.time.Duration longest);

  boolean confirm(String question, String action);

  /**
   * What to do with files that already exist, or empty to give up.
   */
  Optional<Conflict> askConflict(String message);
}
