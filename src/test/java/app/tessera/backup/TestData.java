package app.tessera.backup;

import app.tessera.profile.ProfileStore;
import app.tessera.settings.Settings;
import app.tessera.settings.SettingsStore;
import app.tessera.sync.SyncSettings;
import app.tessera.sync.SyncStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/** Data of Tessera in a folder, without windows. */
public final class TestData implements BackupService.Data {

    private final SettingsStore settings;
    private final ProfileStore hosts;
    private final Path sync;
    public int hostChanges;

    public TestData(Path directory) throws IOException {
        settings = new SettingsStore(directory.resolve("settings.json"));
        hosts = ProfileStore.open(directory.resolve("profiles.json"));
        sync = directory.resolve("sync.json");
    }

    @Override
    public Settings settings() throws IOException {
        return settings.load();
    }

    @Override
    public void apply(Settings changed) throws IOException {
        settings.save(changed);
    }

    @Override
    public ProfileStore hosts() {
        return hosts;
    }

    @Override
    public void hostsChanged() {
        hostChanges++;
    }

    @Override
    public Optional<SyncSettings> sync() throws IOException {
        return Files.exists(sync) ? Optional.of(SyncStore.parse(Files.readAllBytes(sync), sync)) : Optional.empty();
    }

    @Override
    public void applySync(SyncSettings changed) throws IOException {
        // As the real store, it does not replace a file that is not valid.
        sync();
        Files.createDirectories(sync.getParent());
        Files.write(sync, SyncStore.format(changed));
    }
}
