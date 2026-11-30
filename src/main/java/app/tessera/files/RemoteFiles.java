package app.tessera.files;

import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.client.SftpClient.Attributes;
import org.apache.sshd.sftp.client.SftpClient.OpenMode;
import org.apache.sshd.sftp.client.extensions.openssh.OpenSSHPosixRenameExtension;
import org.apache.sshd.sftp.common.SftpConstants;
import org.apache.sshd.sftp.common.SftpException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Files of a remote host, through one SFTP channel. All the methods wait for the server. Closing it
 * from another thread makes a waiting method fail, which is how operations are cancelled.
 */
public final class RemoteFiles implements AutoCloseable {

    /** Deeper folders are refused, because a server could otherwise make them endless. */
    static final int MAX_DEPTH = 100;

    private static final Logger LOG = LoggerFactory.getLogger(RemoteFiles.class);
    private static final int PERMISSION_BITS = 0777;

    private interface Operation<T> {
        T run() throws IOException;
    }

    private interface Action {
        void run() throws IOException;
    }

    private final SftpClient client;

    public RemoteFiles(SftpClient client) {
        this.client = client;
    }

    /** The initial folder, usually the user's home. */
    public String home() throws IOException {
        return resolve(".");
    }

    /** Returns the absolute path, without links. */
    public String resolve(String path) throws IOException {
        return attempt(path, () -> client.canonicalPath(path));
    }

    /** Lists a folder. Entries with a name that is not safe are left out. */
    public List<RemoteFile> list(String folder) throws IOException {
        return attempt(folder, () -> {
            var files = new ArrayList<RemoteFile>();
            for (var entry : client.readDir(folder)) {
                var name = entry.getFilename();
                if (name.equals(".") || name.equals("..")) {
                    continue;
                }
                try {
                    RemoteFile.checkName(name);
                } catch (IllegalArgumentException _) {
                    LOG.warn("The server sent a file name that is not safe, so it was left out");
                    continue;
                }
                files.add(describe(name, join(folder, name), entry.getAttributes()));
            }
            return files;
        });
    }

    /** Describes a file without following its last link, or returns empty if there is none. */
    public Optional<RemoteFile> find(String path) throws IOException {
        return attempt(path, () -> {
            try {
                return Optional.of(describe(nameOf(path), path, client.lstat(path)));
            } catch (SftpException e) {
                if (e.getStatus() == SftpConstants.SSH_FX_NO_SUCH_FILE) {
                    return Optional.empty();
                }
                throw e;
            }
        });
    }

    public void makeFolder(String path) throws IOException {
        perform(path, () -> client.mkdir(path));
    }

    /** Renames a file inside its folder. Never replaces another file. */
    public void rename(RemoteFile file, String newName) throws IOException {
        var target = join(parentOf(file.path()), RemoteFile.checkName(newName));
        if (target.equals(file.path())) {
            return;
        }
        if (find(target).isPresent()) {
            throw new FilesException("Esiste già: " + RemoteFile.visible(newName));
        }
        perform(file.path(), () -> client.rename(file.path(), target));
    }

    /** Deletes a file, or a folder with its contents. Links are deleted, but never followed. */
    public void delete(RemoteFile file) throws IOException {
        delete(file, 0);
    }

    private void delete(RemoteFile file, int depth) throws IOException {
        checkDepth(depth);
        if (file.link() || !file.folder()) {
            perform(file.path(), () -> client.remove(file.path()));
            return;
        }
        for (var child : list(file.path())) {
            delete(child, depth + 1);
        }
        perform(file.path(), () -> client.rmdir(file.path()));
    }

    InputStream read(String path) throws IOException {
        return attempt(path, () -> client.read(path));
    }

    /** Creates a file that only its owner can read. Fails if it exists. */
    OutputStream create(String path) throws IOException {
        return attempt(path, () -> {
            var output = client.write(path, Set.of(OpenMode.Write, OpenMode.Create, OpenMode.Exclusive));
            try {
                setPermissions(path, 0600);
                return output;
            } catch (IOException e) {
                try (output) {
                    throw e;
                }
            }
        });
    }

    /** Sets the permissions, if the server supports them. */
    void setPermissions(String path, int permissions) throws IOException {
        perform(path, () -> {
            try {
                client.setStat(path, new Attributes().perms(permissions & PERMISSION_BITS));
            } catch (SftpException e) {
                if (e.getStatus() != SftpConstants.SSH_FX_OP_UNSUPPORTED) {
                    throw e;
                }
            }
        });
    }

    void remove(String path) throws IOException {
        perform(path, () -> client.remove(path));
    }

    /** Moves a complete file to its place, which must be free. */
    void publish(String temporary, String target) throws IOException {
        perform(target, () -> client.rename(temporary, target));
    }

    /** Whether the server can replace a file in one step. */
    boolean canReplace() {
        var extension = client.getExtension(OpenSSHPosixRenameExtension.class);
        return extension != null && extension.isSupported();
    }

    /** Moves a complete file over another one in one step, so one of the two is always in place. */
    void publishOver(String temporary, String target) throws IOException {
        if (!canReplace()) {
            throw new FilesException("Il server non può sostituire i file in modo sicuro: "
                    + RemoteFile.visible(target) + " non è stato modificato");
        }
        perform(target, () -> client.getExtension(OpenSSHPosixRenameExtension.class)
                .posixRename(temporary, target));
    }

    public boolean isOpen() {
        return client.isOpen();
    }

    @Override
    public void close() throws IOException {
        client.close();
    }

    public static String join(String folder, String name) {
        return folder.endsWith("/") ? folder + name : folder + "/" + name;
    }

    /** The folder that contains a path, which for the root is the root itself. */
    public static String parentOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash <= 0 ? "/" : path.substring(0, slash);
    }

    static void checkDepth(int depth) throws FilesException {
        if (depth > MAX_DEPTH) {
            throw new FilesException("Ci sono troppe cartelle una dentro l'altra");
        }
    }

    private static String nameOf(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private RemoteFile describe(String name, String path, Attributes attributes) throws IOException {
        var target = attributes;
        if (attributes.isSymbolicLink()) {
            try {
                target = client.stat(path);
            } catch (SftpException _) {
                // A broken link, or one that cannot be read, is neither a folder nor a file.
            }
        }
        var modified = attributes.getModifyTime();
        return new RemoteFile(name, path, target.isDirectory(), attributes.isSymbolicLink(),
                target.isRegularFile(), target.getSize(),
                modified == null ? Instant.EPOCH : modified.toInstant(),
                target.getPermissions() & PERMISSION_BITS);
    }

    private static void perform(String path, Action action) throws IOException {
        attempt(path, () -> {
            action.run();
            return null;
        });
    }

    private static <T> T attempt(String path, Operation<T> operation) throws IOException {
        try {
            return operation.run();
        } catch (SftpException e) {
            throw explain(path, e);
        } catch (UncheckedIOException e) {
            // Listing a folder reports its errors this way.
            throw e.getCause() instanceof SftpException known ? explain(path, known) : e.getCause();
        }
    }

    /** Turns an error of the server into a message. Servers often give no useful details. */
    static FilesException explain(String path, SftpException error) {
        var name = RemoteFile.visible(path);
        return new FilesException(switch (error.getStatus()) {
            case SftpConstants.SSH_FX_NO_SUCH_FILE -> "Non esiste: " + name;
            case SftpConstants.SSH_FX_PERMISSION_DENIED -> "Permesso negato: " + name;
            case SftpConstants.SSH_FX_FILE_ALREADY_EXISTS -> "Esiste già: " + name;
            case SftpConstants.SSH_FX_OP_UNSUPPORTED -> "Operazione non supportata dal server: " + name;
            case SftpConstants.SSH_FX_NO_SPACE_ON_FILESYSTEM, SftpConstants.SSH_FX_QUOTA_EXCEEDED ->
                    "Spazio esaurito sul server: " + name;
            case SftpConstants.SSH_FX_NO_CONNECTION, SftpConstants.SSH_FX_CONNECTION_LOST ->
                    "Connessione persa";
            default -> "Operazione non riuscita sul server: " + name;
        }, error);
    }
}
