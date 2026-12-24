package app.tessilla.storage;

import java.nio.file.Path;
import java.util.Map;

/**
 * Finds the documents folder of the user, whose name depends on the language of the desktop.
 */
public final class DocumentsFolder {

  private DocumentsFolder() {
  }

  /**
   * Returns the folder chosen in the desktop, or the home folder.
   */
  public static Path find(Map<String, String> environment, Path home) {
    return UserFolders.configured(UserFolders.Kind.DOCUMENTS, environment, home).orElse(home);
  }
}
