package app.tessilla.storage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/** Writes files that only their owner can read. */
public final class PrivateFile {

    private PrivateFile() {
    }

    /** Replaces a file in one step, so a crash leaves either the old contents or the new ones. */
    public static void replace(Path file, byte[] contents) throws IOException {
        // Replace the target of a symbolic link, not the link itself.
        var target = Files.exists(file) ? file.toRealPath() : file.toAbsolutePath();
        var directory = target.getParent();
        Files.createDirectories(directory,
                OwnerOnly.directory());
        var temporary = Files.createTempFile(directory, target.getFileName().toString(), ".tmp",
                OwnerOnly.file());
        try {
            var bytes = ByteBuffer.wrap(contents);
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                while (bytes.hasRemaining()) {
                    channel.write(bytes);
                }
                channel.force(true);
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            // Windows cannot open a folder, and its file system records the rename by itself.
            if (OwnerOnly.posix()) {
                try (var parent = FileChannel.open(directory, StandardOpenOption.READ)) {
                    parent.force(true);
                }
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
