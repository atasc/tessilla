package app.tessera.files;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Optional;

/**
 * Files of a remote host, through one channel. All the methods wait for the server. Closing it from
 * another thread makes a waiting method fail, which is how operations are cancelled.
 */
public interface RemoteFiles extends AutoCloseable {

    /** Deeper folders are refused, because a server could otherwise make them endless. */
    int MAX_DEPTH = 100;

    /** The bits of the permissions that are read and changed: never the special ones, like setuid. */
    int PERMISSION_BITS = 0777;

    /** The initial folder, usually the user's home. */
    default String home() throws IOException {
        return resolve(".");
    }

    /** Returns the absolute path, without links. */
    String resolve(String path) throws IOException;

    /** Lists a folder. Entries with a name that is not safe are left out. */
    List<RemoteFile> list(String folder) throws IOException;

    /** Describes a file without following its last link, or returns empty if there is none. */
    Optional<RemoteFile> find(String path) throws IOException;

    void makeFolder(String path) throws IOException;

    /** Renames a file inside its folder. Never replaces another file. */
    void rename(RemoteFile file, String newName) throws IOException;

    /** Deletes a file, or a folder with its contents. Links are deleted, but never followed. */
    void delete(RemoteFile file) throws IOException;

    /** Reads a file. Nothing else can use this channel until the stream is closed. */
    InputStream read(String path) throws IOException;

    /**
     * Creates a file that only its owner can read. Fails if it exists. Nothing else can use this
     * channel until the stream is closed.
     *
     * @param size exact number of bytes that will be written, which some protocols need in advance
     */
    OutputStream create(String path, long size) throws IOException;

    /** Sets the permissions, if the server supports them. */
    void setPermissions(String path, int permissions) throws IOException;

    void remove(String path) throws IOException;

    /** Moves a complete file to its place, which must be free. */
    void publish(String temporary, String target) throws IOException;

    /** Whether the server can replace a file in one step. */
    boolean canReplace();

    /** Moves a complete file over another one in one step, so one of the two is always in place. */
    void publishOver(String temporary, String target) throws IOException;

    boolean isOpen();

    @Override
    void close() throws IOException;

    static String join(String folder, String name) {
        return folder.endsWith("/") ? folder + name : folder + "/" + name;
    }

    /** The folder that contains a path, which for the root is the root itself. */
    static String parentOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash <= 0 ? "/" : path.substring(0, slash);
    }

    static void checkDepth(int depth) throws FilesException {
        if (depth > MAX_DEPTH) {
            throw new FilesException("Ci sono troppe cartelle una dentro l'altra");
        }
    }
}
