package app.tessera.files;

import app.tessera.storage.UserDirectories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;

/**
 * Private folders for files that other programs can use until Tessera ends. Those left by a process
 * that did not end well are deleted when another one needs a folder. Thread-safe.
 */
public final class Scratch implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(Scratch.class);

    private final Path root;
    private final Path own;
    private boolean cleaned;

    public Scratch(Path root) {
        this.root = root;
        own = root.resolve(ProcessHandle.current().pid() + "-" + UUID.randomUUID());
    }

    public static Path defaultFolder() {
        return UserDirectories.cache().resolve("clipboard");
    }

    /** Makes a new empty folder that only the user can read. */
    public synchronized Path create() throws IOException {
        var onlyOwner = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));
        Files.createDirectories(root, onlyOwner);
        if (!cleaned) {
            cleaned = true;
            deleteAbandoned();
        }
        Files.createDirectories(own, onlyOwner);
        return Files.createTempDirectory(own, "", onlyOwner);
    }

    /** Deletes a folder made by {@link #create}, with what it contains. Others are left alone. */
    public synchronized void remove(Path folder) {
        var absolute = folder.toAbsolutePath().normalize();
        if (absolute.getParent() != null && absolute.getParent().equals(own) && Files.isDirectory(absolute)) {
            delete(absolute);
        }
    }

    private void deleteAbandoned() throws IOException {
        try (var folders = Files.newDirectoryStream(root)) {
            for (var folder : folders) {
                var name = folder.getFileName().toString();
                if (name.matches("\\d{1,18}-[0-9a-f-]{36}")
                        && ProcessHandle.of(Long.parseLong(name.substring(0, name.indexOf('-')))).isEmpty()) {
                    delete(folder);
                }
            }
        }
    }

    /** Never follows links. */
    private static void delete(Path folder) {
        try {
            Files.walkFileTree(folder, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path found, BasicFileAttributes attributes)
                        throws IOException {
                    // A downloaded folder can be read-only.
                    Files.setPosixFilePermissions(found, PosixFilePermissions.fromString("rwx------"));
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path found, IOException problem) throws IOException {
                    Files.delete(found);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            LOG.warn("Could not delete a temporary folder", e);
        }
    }

    @Override
    public synchronized void close() {
        if (Files.isDirectory(own)) {
            delete(own);
        }
    }
}
