package app.tessilla.files;

import java.io.IOException;
import java.util.Arrays;
import java.util.Optional;

import static app.tessilla.i18n.Texts.tr;

/**
 * The exact contents of a remote file being edited, and how to save new contents over it in one step.
 * Saving first checks that nobody else changed the file.
 */
public final class RemoteCopy {

    private final String path;
    private final int permissions;
    private final byte[] contents;
    private final int maxBytes;

    private RemoteCopy(String path, int permissions, byte[] contents, int maxBytes) {
        this.path = path;
        this.permissions = permissions;
        this.contents = contents;
        this.maxBytes = maxBytes;
    }

    /** Reads a file. Fails if it could not be saved safely later, or if it is larger than {@code maxBytes}. */
    public static RemoteCopy load(RemoteFiles remote, RemoteFile file, int maxBytes) throws IOException {
        if (!remote.canReplace()) {
            throw new FilesException(tr("remoteText.unsafeReplace"));
        }
        var found = remote.find(file.path()).filter(RemoteFile::regular)
                .orElseThrow(() -> new FilesException(tr("remoteText.notFile", file.label())));
        if (found.size() > maxBytes) {
            throw tooLarge(maxBytes);
        }
        // Later, the file must be replaced and not a link to it.
        var path = found.link() ? remote.resolve(file.path()) : file.path();
        return new RemoteCopy(path, found.permissions(), read(remote, path, maxBytes), maxBytes);
    }

    public String path() {
        return path;
    }

    /** Name of the file, without its folder. */
    public String name() {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    public byte[] contents() {
        return contents.clone();
    }

    /** Whether these are the contents that this copy has. */
    public boolean contains(byte[] other) {
        return Arrays.equals(contents, other);
    }

    /**
     * Saves other contents in one step, and returns what is now on the server. Compares the whole
     * contents first, because size and time do not reveal every change.
     *
     * @param anyway whether to also replace changes made by others
     * @return empty, without saving, if the file was changed or deleted by others
     */
    public Optional<RemoteCopy> save(RemoteFiles remote, byte[] changed, boolean anyway) throws IOException {
        if (changed.length > maxBytes) {
            throw tooLarge(maxBytes);
        }
        var found = remote.find(path);
        boolean same = found.filter(file -> file.regular() && !file.link() && file.size() == contents.length)
                .isPresent() && Arrays.equals(read(remote, path, maxBytes), contents);
        if (!same && !anyway) {
            return Optional.empty();
        }
        if (found.isPresent() && (!found.get().regular() || found.get().link())) {
            throw new FilesException(tr("remoteText.somethingElse", RemoteFile.visible(path)));
        }
        int wanted = found.map(RemoteFile::permissions).orElse(permissions);
        var temporary = RemoteFiles.join(RemoteFiles.parentOf(path), PartialFiles.newName());
        try {
            try (var output = remote.create(temporary, changed.length)) {
                output.write(changed);
            }
            remote.setPermissions(temporary, wanted);
            if (found.isPresent()) {
                remote.publishOver(temporary, path);
            } else {
                remote.publish(temporary, path);
            }
        } catch (IOException | RuntimeException e) {
            remove(remote, temporary, e);
            throw e;
        }
        return Optional.of(new RemoteCopy(path, wanted, changed.clone(), maxBytes));
    }

    private static void remove(RemoteFiles remote, String temporary, Exception problem) {
        try {
            if (remote.find(temporary).isPresent()) {
                remote.remove(temporary);
            }
        } catch (IOException | RuntimeException e) {
            problem.addSuppressed(e);
        }
    }

    private static byte[] read(RemoteFiles remote, String path, int maxBytes) throws IOException {
        try (var input = remote.read(path)) {
            var bytes = input.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw tooLarge(maxBytes);
            }
            // Some protocols can only use the channel again after the end was read.
            if (input.read() >= 0) {
                throw tooLarge(maxBytes);
            }
            return bytes;
        }
    }

    static FilesException tooLarge(int maxBytes) {
        return new FilesException(tr("remoteText.tooLarge", maxBytes / 1024 / 1024));
    }
}
