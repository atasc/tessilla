package app.tessilla.backup;

import app.tessilla.profile.ProfileStore;
import app.tessilla.settings.Settings;
import app.tessilla.sync.SyncSettings;
import app.tessilla.vault.Vault;

import java.io.IOException;
import java.util.Optional;

import static app.tessilla.i18n.Texts.tr;

/**
 * Collects the data for a backup, and imports it. Importing never removes anything. Call
 * {@link #check} first, then import the credentials, then the rest: a wrong password changes nothing.
 * Except for {@link #importCredentials}, use on the JavaFX thread only.
 */
public final class BackupService {

    /** The data of the running application, also used by its open windows. */
    public interface Data {

        /** The saved preferences. Fails if their file is not valid. */
        Settings settings() throws IOException;

        /** Saves and applies the preferences. */
        void apply(Settings settings) throws IOException;

        ProfileStore hosts() throws IOException;

        /** Called after the hosts change. */
        void hostsChanged();

        /** Where the preferences are synchronized, if anywhere. Fails if their file is not valid. */
        Optional<SyncSettings> sync() throws IOException;

        /** Saves and applies the synchronization, in place of the current one. */
        void applySync(SyncSettings sync) throws IOException;
    }

    /** The parts to export or import. */
    public record Parts(boolean settings, boolean hosts, boolean credentials, boolean sync) {
    }

    private final Data data;
    private final Vault vault;

    public BackupService(Data data, Vault vault) {
        this.data = data;
        this.vault = vault;
    }

    public Backup create(Parts parts) throws IOException {
        var backup = new Backup(
                parts.settings() ? Optional.of(data.settings()) : Optional.empty(),
                parts.hosts() ? Optional.of(data.hosts().hosts()) : Optional.empty(),
                parts.credentials() ? vault.copy() : Optional.empty(),
                parts.sync() ? data.sync() : Optional.empty());
        if (backup.isEmpty()) {
            throw new IllegalArgumentException(tr("backupService.nothingToExport"));
        }
        return backup;
    }

    /** Fails if the chosen parts cannot be imported, for every reason that can be known before starting. */
    public void check(Backup backup, Parts parts, boolean replace) throws IOException {
        if (!parts.settings() && !parts.hosts() && !parts.credentials() && !parts.sync()) {
            throw new IllegalArgumentException(tr("backupService.nothingToImport"));
        }
        if (parts.credentials() && vault.state() == Vault.State.LOCKED) {
            throw new IllegalArgumentException(tr("backupService.locked"));
        }
        if (parts.settings()) {
            // New preferences cannot replace a file that is not valid.
            data.settings();
        }
        if (parts.hosts()) {
            data.hosts().checkMerge(backup.hosts().orElseThrow(), replace);
        }
        if (parts.sync()) {
            // As for the preferences: a file that is not valid is not replaced.
            data.sync();
        }
    }

    /**
     * Slow on purpose: do not call it on the JavaFX thread.
     *
     * @param password master password of the vault in the backup
     * @return how many credentials were added or replaced
     */
    public int importCredentials(Backup backup, String password, boolean replace) throws IOException {
        return vault.merge(backup.vault().orElseThrow(), password, replace);
    }

    /** Returns how many hosts were added or replaced. */
    public int importHosts(Backup backup, boolean replace) throws IOException {
        int count = data.hosts().merge(backup.hosts().orElseThrow(), replace);
        data.hostsChanged();
        return count;
    }

    public void importSettings(Backup backup) throws IOException {
        data.apply(backup.settings().orElseThrow());
    }

    /** Replaces the synchronization. It needs its credential: import the vault first. */
    public void importSync(Backup backup) throws IOException {
        data.applySync(backup.sync().orElseThrow());
    }

    /** Whether there is a synchronization to export. */
    public boolean hasSync() {
        try {
            return data.sync().isPresent();
        } catch (IOException _) {
            // Exporting it would fail: the Cloud tab says why.
            return false;
        }
    }
}
