package app.tessilla.plugin;

import app.tessilla.plugin.api.PluginStore;
import app.tessilla.storage.OwnerOnly;
import app.tessilla.storage.PrivateFile;
import app.tessilla.storage.UserDirectories;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** The folders of a plugin, below those of Tessilla, readable only by the user. */
record Folders(Path config, Path state, Path cache) implements PluginStore {

    static Folders of(String id) {
        return new Folders(UserDirectories.config().resolve("plugins").resolve(id),
                UserDirectories.state().resolve("plugins").resolve(id),
                UserDirectories.cache().resolve("plugins").resolve(id));
    }

    @Override
    public Path configFolder() throws IOException {
        return created(config);
    }

    @Override
    public Path stateFolder() throws IOException {
        return created(state);
    }

    @Override
    public Path cacheFolder() throws IOException {
        return created(cache);
    }

    @Override
    public void writePrivately(Path file, byte[] contents) throws IOException {
        PrivateFile.replace(file, contents);
    }

    private static Path created(Path folder) throws IOException {
        return Files.createDirectories(folder, OwnerOnly.directory());
    }
}
