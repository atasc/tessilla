package app.tessilla.backup;

import app.tessilla.profile.ProfileStore;
import app.tessilla.settings.Settings;
import app.tessilla.settings.SettingsStore;
import app.tessilla.sync.SyncSettings;
import app.tessilla.sync.SyncStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/** Data of Tessilla in a folder, without windows. */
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
