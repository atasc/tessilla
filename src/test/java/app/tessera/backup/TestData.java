package app.tessera.backup;

import app.tessera.profile.ProfileStore;
import app.tessera.settings.Settings;
import app.tessera.settings.SettingsStore;

import java.io.IOException;
import java.nio.file.Path;

/** Data of Tessera in a folder, without windows. */
public final class TestData implements BackupService.Data {

    private final SettingsStore settings;
    private final ProfileStore hosts;
    public int hostChanges;

    public TestData(Path directory) throws IOException {
        settings = new SettingsStore(directory.resolve("settings.json"));
        hosts = ProfileStore.open(directory.resolve("profiles.json"));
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
}
