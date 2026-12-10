package app.tessilla.storage;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * Attributes that let only the owner read new files and folders. Windows has no POSIX permissions: there the
 * attributes are empty, and new files keep those of the folder, which in the user's profile is already private.
 */
public final class OwnerOnly {

    private static final boolean POSIX = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");

    private static final FileAttribute<?>[] NONE = new FileAttribute<?>[0];

    private OwnerOnly() {
    }

    /** True when the default file system has POSIX permissions. */
    public static boolean posix() {
        return POSIX;
    }

    /** For a new folder: rwx------. */
    public static FileAttribute<?>[] directory() {
        return attributes("rwx------");
    }

    /** For a new file: rw-------. */
    public static FileAttribute<?>[] file() {
        return attributes("rw-------");
    }

    /** Lets the owner read, change and enter a folder that may be read-only. */
    public static void makeWritable(Path folder) throws IOException {
        if (POSIX) {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        } else {
            folder.toFile().setWritable(true);
        }
    }

    private static FileAttribute<?>[] attributes(String permissions) {
        return POSIX
                ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(permissions))}
                : NONE;
    }
}
