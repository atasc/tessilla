package app.tessera.files;

import java.time.Instant;

/**
 * A file on the remote host. The server chooses the names, so a name that could point outside its
 * folder is refused here, and the rest of the code can rely on it.
 *
 * @param path        absolute path, with {@code /} as separator
 * @param folder      whether it can be opened as a folder, also through a link
 * @param link        whether it is a symbolic link
 * @param regular     whether its contents can be read, also through a link
 * @param permissions Unix permissions
 */
public record RemoteFile(String name, String path, boolean folder, boolean link, boolean regular,
                         long size, Instant modified, int permissions) {

    public RemoteFile {
        checkName(name);
    }

    /** Checks the name of a single file or folder, and returns it. */
    public static String checkName(String name) {
        if (name.isEmpty() || name.equals(".") || name.equals("..")
                || name.indexOf('/') >= 0 || name.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Nome non valido");
        }
        return name;
    }

    /** The name without characters that could disguise it, only for showing it. */
    public String label() {
        return visible(name);
    }

    /** Replaces control and direction characters, which could make a text look like another one. */
    public static String visible(String text) {
        var result = new StringBuilder();
        text.codePoints()
                .map(c -> Character.getType(c) == Character.CONTROL || Character.getType(c) == Character.FORMAT
                        || Character.getType(c) == Character.LINE_SEPARATOR
                        || Character.getType(c) == Character.PARAGRAPH_SEPARATOR ? '�' : c)
                .forEach(result::appendCodePoint);
        return result.toString();
    }
}
