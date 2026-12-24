package app.tessilla.files;

import java.util.Comparator;
import java.util.List;

/**
 * A path that is being typed, split where the last folder ends. The folder is kept as it was
 * written, because {@code ~} or a link must not change under the hands of the user.
 *
 * @param parent what was typed up to the last separator, included, or an empty string
 * @param prefix start of the name that is being typed
 */
public record PathCompletion(String parent, String prefix) {

  /**
   * @param separators characters that separate the folders
   */
  public static PathCompletion of(String typed, String separators) {
    var text = typed.stripLeading();
    int end = text.length();
    while (end > 0 && separators.indexOf(text.charAt(end - 1)) < 0) {
      end--;
    }
    return new PathCompletion(text.substring(0, end), text.substring(end));
  }

  /**
   * The names that start as the typed one, in alphabetical order. Hidden folders are many, and
   * rarely wanted: as in a shell, they need the dot.
   */
  public List<String> matches(List<String> folders) {
    return folders.stream()
        .filter(name -> name.regionMatches(true, 0, prefix, 0, prefix.length()))
        .filter(name -> prefix.startsWith(".") || !name.startsWith("."))
        // A text field would drop some of these characters, and the path would be another one.
        .filter(name -> RemoteFile.visible(name).equals(name))
        .sorted(Comparator.comparing((String name) -> name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(Comparator.naturalOrder()))
        .toList();
  }
}
