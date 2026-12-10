package app.tessilla.files;

import app.tessilla.storage.OwnerOnly;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributes;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static app.tessilla.i18n.Texts.tr;

/** Operations on the files of this computer. Their errors have a message meant for the user. */
public final class LocalFiles {

    private interface Operation<T> {
        T run() throws IOException;
    }

    private LocalFiles() {
    }

    /** Lists a folder. Files that disappear in the meantime are left out. */
    public static List<LocalFile> list(Path folder) throws FilesException {
        return attempt(() -> {
            var files = new ArrayList<LocalFile>();
            try (var children = Files.newDirectoryStream(folder)) {
                for (var child : children) {
                    try {
                        files.add(describe(child));
                    } catch (NoSuchFileException _) {
                        // Deleted after the folder was read.
                    }
                }
            } catch (java.nio.file.DirectoryIteratorException e) {
                throw e.getCause();
            }
            return files;
        });
    }

    /** Describes a file without following its last link, or returns empty if there is none. */
    static Optional<LocalFile> find(Path path) throws FilesException {
        return attempt(() -> {
            try {
                return Optional.of(describe(path));
            } catch (NoSuchFileException _) {
                return Optional.empty();
            }
        });
    }

    /** Returns the absolute path, without links. */
    public static Path resolve(Path path) throws FilesException {
        return attempt(path::toRealPath);
    }

    public static void makeFolder(Path parent, String name) throws FilesException {
        var target = parent.resolve(RemoteFile.checkName(name));
        attempt(() -> Files.createDirectory(target));
    }

    /** Makes an empty file. Never replaces anything. */
    public static void makeFile(Path parent, String name) throws FilesException {
        var target = parent.resolve(RemoteFile.checkName(name));
        attempt(() -> Files.createFile(target));
    }

    /** Renames a file inside its folder. Never replaces another file. */
    public static void rename(LocalFile file, String newName) throws FilesException {
        var target = file.path().resolveSibling(RemoteFile.checkName(newName));
        attempt(() -> Files.move(file.path(), target));
    }

    /** Deletes a file, or a folder with its contents. Links are deleted, but never followed. */
    public static void delete(LocalFile file) throws FilesException {
        attempt(() -> Files.walkFileTree(file.path(), new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path found, BasicFileAttributes attributes) throws IOException {
                Files.delete(found);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path folder, IOException problem) throws IOException {
                if (problem != null) {
                    throw problem;
                }
                Files.delete(folder);
                return FileVisitResult.CONTINUE;
            }
        }));
    }

    private static LocalFile describe(Path path) throws IOException {
        return OwnerOnly.posix() ? describePosix(path) : describeDos(path);
    }

    /**
     * Windows has no POSIX permissions: they are shown as a Unix system would give them, from the read-only
     * flag of DOS. The owner comes from the access list, and stays empty when it cannot be read.
     */
    private static LocalFile describeDos(Path path) throws IOException {
        var own = Files.readAttributes(path, DosFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        var target = own;
        if (own.isSymbolicLink()) {
            try {
                target = Files.readAttributes(path, DosFileAttributes.class);
            } catch (IOException _) {
                // A broken link is neither a folder nor a file.
            }
        }
        int permissions = target.isDirectory() ? 0755 : target.isReadOnly() ? 0444 : 0644;
        String owner;
        try {
            // The name starts with the computer or the domain: the user is enough in a column.
            var name = Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).getName();
            owner = name.substring(name.lastIndexOf('\\') + 1);
        } catch (IOException | UnsupportedOperationException _) {
            owner = "";
        }
        return new LocalFile(path, path.getFileName().toString(), target.isDirectory(), own.isSymbolicLink(),
                target.isRegularFile(), target.size(), own.lastModifiedTime().toInstant(), permissions, owner);
    }

    private static LocalFile describePosix(Path path) throws IOException {
        var own = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        var target = own;
        if (own.isSymbolicLink()) {
            try {
                target = Files.readAttributes(path, PosixFileAttributes.class);
            } catch (IOException _) {
                // A broken link is neither a folder nor a file.
            }
        }
        return new LocalFile(path, path.getFileName().toString(), target.isDirectory(), own.isSymbolicLink(),
                target.isRegularFile(), target.size(), own.lastModifiedTime().toInstant(),
                bits(target.permissions()), own.owner().getName());
    }

    static int bits(Set<PosixFilePermission> permissions) {
        int bits = 0;
        for (var permission : permissions) {
            // The constants go from the highest bit (read by owner) to the lowest (execute by others).
            bits |= 0400 >> permission.ordinal();
        }
        return bits;
    }

    private static <T> T attempt(Operation<T> operation) throws FilesException {
        try {
            return operation.run();
        } catch (IOException e) {
            throw e instanceof FilesException known ? known : new FilesException(explain(e), e);
        }
    }

    /** Turns a local error into a message. */
    static String explain(IOException error) {
        return switch (error) {
            case AccessDeniedException denied -> tr("localFiles.denied", denied.getFile());
            case NoSuchFileException missing -> tr("localFiles.missing", missing.getFile());
            case FileAlreadyExistsException existing -> tr("localFiles.exists", existing.getFile());
            case NotDirectoryException other -> tr("localFiles.notFolder", other.getFile());
            case DirectoryNotEmptyException full -> tr("localFiles.notEmpty", full.getFile());
            default -> tr("localFiles.failed", error.getMessage());
        };
    }
}
