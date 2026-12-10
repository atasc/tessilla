package app.tessilla.files;

import java.nio.file.Path;
import java.time.Instant;

/**
 * A file on this computer.
 */
public record LocalFile(Path path, String name, boolean folder, boolean link, boolean regular,
                        long size, Instant modified, int permissions, String owner) implements FileEntry {
}
