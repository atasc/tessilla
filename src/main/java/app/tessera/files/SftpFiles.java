package app.tessera.files;

import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.util.buffer.ByteArrayBuffer;
import org.apache.sshd.sftp.client.RawSftpClient;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.client.SftpClient.Attributes;
import org.apache.sshd.sftp.client.SftpClient.OpenMode;
import org.apache.sshd.sftp.client.SftpClientFactory;
import org.apache.sshd.sftp.client.impl.SftpOutputStreamAsync;
import org.apache.sshd.sftp.client.impl.SftpResponse;
import org.apache.sshd.sftp.client.impl.SftpStatus;
import org.apache.sshd.sftp.client.extensions.openssh.OpenSSHPosixRenameExtension;
import org.apache.sshd.sftp.common.SftpConstants;
import org.apache.sshd.sftp.common.SftpException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Files of a remote host, through one SFTP channel. */
final class SftpFiles implements RemoteFiles {

    private static final Logger LOG = LoggerFactory.getLogger(SftpFiles.class);

    private static final int SPECIAL_BITS = 07000;
    /** Requests sent before reading their answers. Servers have limits too. */
    private static final int MAX_REQUESTS = 64;

    private interface Operation<T> {
        T run() throws IOException;
    }

    private interface Action {
        void run() throws IOException;
    }

    private final SftpClient client;

    private SftpFiles(SftpClient client) {
        this.client = client;
    }

    static SftpFiles open(ClientSession session) throws IOException {
        return new SftpFiles(SftpClientFactory.instance().createSftpClient(session));
    }

    @Override
    public String resolve(String path) throws IOException {
        return attempt(path, () -> client.canonicalPath(path));
    }

    @Override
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
                files.add(describe(name, RemoteFiles.join(folder, name), entry.getAttributes()));
            }
            return files;
        });
    }

    @Override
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

    @Override
    public List<String> findExisting(String folder, List<String> names) throws IOException {
        var existing = new ArrayList<String>();
        for (int start = 0; start < names.size(); start += MAX_REQUESTS) {
            findTogether(folder, names.subList(start, Math.min(names.size(), start + MAX_REQUESTS)), existing);
        }
        return existing;
    }

    /** Sends all the requests and then reads the answers, so the distance of the server counts only once. */
    private void findTogether(String folder, List<String> names, List<String> existing) throws IOException {
        var raw = (RawSftpClient) client;
        var requests = new ArrayList<Integer>();
        for (var name : names) {
            var request = new ByteArrayBuffer();
            request.putString(RemoteFiles.join(folder, name), client.getNameDecodingCharset());
            if (client.getVersion() >= SftpConstants.SFTP_V4) {
                // The details wanted, which here do not matter.
                request.putInt(SftpConstants.SSH_FILEXFER_ATTR_SIZE);
            }
            requests.add(raw.send(SftpConstants.SSH_FXP_LSTAT, request));
        }
        FilesException problem = null;
        // Every answer is read even after a problem, or the client would keep it.
        for (int i = 0; i < names.size(); i++) {
            var path = RemoteFiles.join(folder, names.get(i));
            var answer = SftpResponse.parse(SftpConstants.SSH_FXP_LSTAT, raw.receive(requests.get(i)));
            if (answer.getType() == SftpConstants.SSH_FXP_ATTRS) {
                existing.add(names.get(i));
                continue;
            }
            int status = answer.getType() == SftpConstants.SSH_FXP_STATUS
                    ? SftpStatus.parse(answer).getStatusCode() : SftpConstants.SSH_FX_BAD_MESSAGE;
            if (status != SftpConstants.SSH_FX_NO_SUCH_FILE && problem == null) {
                problem = explain(path, new SftpException(status, "Could not check the file"));
            }
        }
        if (problem != null) {
            throw problem;
        }
    }

    @Override
    public void makeFolder(String path) throws IOException {
        perform(path, () -> client.mkdir(path));
    }

    @Override
    public void makeFile(String path) throws IOException {
        // Servers often give only a generic error for a file that exists.
        if (find(path).isPresent()) {
            throw new FilesException("Esiste già: " + RemoteFile.visible(path));
        }
        perform(path, () -> client.write(path, Set.of(OpenMode.Write, OpenMode.Create, OpenMode.Exclusive)).close());
    }

    @Override
    public void move(RemoteFile file, String target) throws IOException {
        if (target.equals(file.path())) {
            return;
        }
        if (find(target).isPresent()) {
            throw new FilesException("Esiste già: " + RemoteFile.visible(target));
        }
        try {
            client.rename(file.path(), target);
        } catch (SftpException e) {
            var problem = explain(file.path(), e);
            // Servers give no details about this.
            throw e.getStatus() != SftpConstants.SSH_FX_FAILURE
                    || RemoteFiles.parentOf(file.path()).equals(RemoteFiles.parentOf(target)) ? problem
                    : new FilesException(problem.getMessage() + ". Con SFTP di solito non si può spostare "
                            + "un file su un altro disco: duplicalo e poi elimina l'originale", e);
        }
    }

    @Override
    public void delete(RemoteFile file) throws IOException {
        delete(file, 0);
    }

    private void delete(RemoteFile file, int depth) throws IOException {
        RemoteFiles.checkDepth(depth);
        if (file.link() || !file.folder()) {
            perform(file.path(), () -> client.remove(file.path()));
            return;
        }
        for (var child : list(file.path())) {
            delete(child, depth + 1);
        }
        perform(file.path(), () -> client.rmdir(file.path()));
    }

    @Override
    public InputStream read(String path) throws IOException {
        return attempt(path, () -> client.read(path));
    }

    @Override
    public InputStream read(String path, long offset) throws IOException {
        return attempt(path, () -> {
            var input = client.read(path);
            try {
                // Only moves the position, because nothing has been asked for yet.
                input.skipNBytes(offset);
                return input;
            } catch (IOException | RuntimeException e) {
                try (input) {
                    throw e;
                }
            }
        });
    }

    @Override
    public OutputStream append(String path, long offset, long size) throws IOException {
        return attempt(path, () -> {
            var output = client.write(path, Set.of(OpenMode.Write));
            if (output instanceof SftpOutputStreamAsync positioned) {
                positioned.setOffset(offset);
                return output;
            }
            try (output) {
                throw new FilesException("Questo trasferimento non si può riprendere");
            }
        });
    }

    @Override
    public OutputStream create(String path, long size) throws IOException {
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

    @Override
    public void setPermissions(String path, int permissions) throws IOException {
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

    @Override
    public void setModified(String path, Instant modified) throws IOException {
        attempt(path, () -> {
            try {
                var time = FileTime.from(modified);
                // The protocol always sets both times together.
                client.setStat(path, new Attributes().accessTime(time).modifyTime(time));
            } catch (SftpException e) {
                LOG.debug("The server did not set the time of a file: {}", e.getStatus());
            }
            return null;
        });
    }

    @Override
    public void changePermissions(RemoteFile file, int permissions, boolean contents) throws IOException {
        RemoteFiles.checkNotLink(file);
        visit(file, contents, 0, found -> {
            int wanted = contents && found.folder() ? RemoteFiles.forFolder(permissions) : permissions;
            perform(found.path(), () -> {
                // Some special bits, like those of shared folders, must stay.
                int special = client.lstat(found.path()).getPermissions() & SPECIAL_BITS;
                client.setStat(found.path(), new Attributes().perms(special | wanted & PERMISSION_BITS));
            });
        });
    }

    @Override
    public void changeOwner(RemoteFile file, String owner, String group, boolean contents) throws IOException {
        RemoteFiles.checkNotLink(file);
        if (!owner.matches("\\d{0,9}") || !group.matches("\\d{0,9}")) {
            throw new FilesException("Con SFTP utente e gruppo si indicano con il loro numero (UID e GID). "
                    + "Con SCP si possono usare i nomi");
        }
        visit(file, contents, 0, found -> perform(found.path(), () -> {
            var current = client.lstat(found.path());
            client.setStat(found.path(), new Attributes().owner(
                    owner.isEmpty() ? current.getUserId() : Integer.parseInt(owner),
                    group.isEmpty() ? current.getGroupId() : Integer.parseInt(group)));
        }));
    }

    private interface Visitor {
        void visit(RemoteFile file) throws IOException;
    }

    /** Visits the contents first, so a change can also close the folder. Links are left out. */
    private void visit(RemoteFile file, boolean contents, int depth, Visitor visitor) throws IOException {
        RemoteFiles.checkDepth(depth);
        if (contents && file.folder()) {
            for (var child : list(file.path())) {
                if (!child.link()) {
                    visit(child, true, depth + 1, visitor);
                }
            }
        }
        visitor.visit(file);
    }

    @Override
    public void removeFolder(String path) throws IOException {
        perform(path, () -> client.rmdir(path));
    }

    @Override
    public void remove(String path) throws IOException {
        perform(path, () -> client.remove(path));
    }

    @Override
    public void publish(String temporary, String target) throws IOException {
        perform(target, () -> client.rename(temporary, target));
    }

    @Override
    public boolean canReplace() {
        var extension = client.getExtension(OpenSSHPosixRenameExtension.class);
        return extension != null && extension.isSupported();
    }

    @Override
    public void publishOver(String temporary, String target) throws IOException {
        if (!canReplace()) {
            throw new FilesException("Il server non può sostituire i file in modo sicuro: "
                    + RemoteFile.visible(target) + " non è stato modificato");
        }
        perform(target, () -> client.getExtension(OpenSSHPosixRenameExtension.class)
                .posixRename(temporary, target));
    }

    @Override
    public boolean isOpen() {
        return client.isOpen();
    }

    @Override
    public void close() throws IOException {
        client.close();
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
                target.getPermissions() & PERMISSION_BITS, owner(attributes));
    }

    private static String owner(Attributes attributes) {
        if (attributes.getOwner() != null && !attributes.getOwner().isEmpty()) {
            return RemoteFile.visible(attributes.getOwner());
        }
        return attributes.getFlags().contains(SftpClient.Attribute.UidGid)
                ? Integer.toString(attributes.getUserId()) : "";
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
