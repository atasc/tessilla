package app.tessilla.plugin.api;

import java.time.Instant;

/**
 * A file or a folder of a {@link FileStore}.
 *
 * @param name     name inside its folder; one with {@code /}, or that is {@code .} or {@code ..}, is left out
 * @param path     absolute path, with {@code /} as separator
 * @param folder   whether it is a folder
 * @param size     bytes, or 0 for a folder
 * @param modified time of the last change, or {@link Instant#EPOCH} if it is not known
 * @since 1.1
 */
public record FileItem(String name, String path, boolean folder, long size, Instant modified) {
}
