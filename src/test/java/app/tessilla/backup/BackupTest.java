package app.tessilla.backup;

import app.tessilla.backup.BackupService.Parts;
import app.tessilla.profile.HostProfile;
import app.tessilla.settings.Command;
import app.tessilla.settings.Settings;
import app.tessilla.settings.Shortcut;
import app.tessilla.settings.Theme;
import app.tessilla.ssh.AuthMethod;
import app.tessilla.sync.SyncSettings;
import app.tessilla.vault.Credential;
import app.tessilla.vault.Credential.KeyCredential;
import app.tessilla.vault.Credential.PasswordCredential;
import app.tessilla.vault.Secret;
import app.tessilla.vault.TestVaults;
import app.tessilla.vault.Vault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Base64;
import java.util.TreeMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupTest {

    private static final String PASSWORD = "password-principale";
    private static final String OTHER_PASSWORD = "un'altra-password";
    private static final String SECRET = "SEGRETO-di-prova";
    private static final Parts ALL = new Parts(true, true, true, true);

    private final Credential login = new PasswordCredential(UUID.randomUUID(), "web", "anna", new Secret(SECRET));
    private final Credential key =
            new KeyCredential(UUID.randomUUID(), "Chiave", "root", "~/.ssh/chiave", new Secret(SECRET + "2"));
    private final HostProfile bastion = host(UUID.randomUUID(), "bastion", null, null);
    private final HostProfile web = host(UUID.randomUUID(), "web", bastion.id(), login.id());
    private final SyncSettings sync = new SyncSettings(true, "https://dav.example.test/remote.php", "/Tessilla",
            login.id(), 120);

    @TempDir
    Path directory;

    private Path file;
    private Vault vault;
    private TestData data;
    private BackupService service;
    private Vault otherVault;
    private TestData otherData;
    private BackupService other;

    @BeforeEach
    void setUp() throws Exception {
        file = directory.resolve("prova.tessilla-backup");
        vault = TestVaults.at(directory.resolve("from/vault.json"));
        data = new TestData(directory.resolve("from"));
        service = new BackupService(data, vault);
        otherVault = TestVaults.at(directory.resolve("to/vault.json"));
        otherData = new TestData(directory.resolve("to"));
        other = new BackupService(otherData, otherVault);

        vault.create(PASSWORD);
        vault.addAll(List.of(login, key));
        vault.lock();
        data.hosts().addAll(List.of(bastion, web));
        var shortcuts = new TreeMap<>(Settings.defaultShortcuts());
        shortcuts.remove(Command.COPY);
        shortcuts.put(Command.HOSTS, Shortcut.parse("Alt+F2"));
        data.apply(new Settings("", 20, 7, false, Theme.DARK, shortcuts));
        data.applySync(sync);
    }

    @Test
    void movesEverythingToANewInstallation() throws Exception {
        // The vault stays locked: exporting needs no password.
        service.create(ALL).save(file);
        assertEquals(Vault.State.LOCKED, vault.state());
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        var text = Files.readString(file);
        assertTrue(text.contains("bastion.test"));
        assertTrue(text.contains("dav.example.test"));
        assertTrue(text.contains("\"version\" : 2"), text);
        for (var secret : List.of(SECRET, PASSWORD)) {
            assertFalse(text.contains(secret));
            assertFalse(text.contains(Base64.getEncoder().withoutPadding().encodeToString(secret.getBytes(UTF_8))));
        }

        var backup = Backup.load(file);
        other.check(backup, ALL, false);
        assertEquals(2, other.importCredentials(backup, PASSWORD, false));
        assertEquals(2, other.importHosts(backup, false));
        other.importSettings(backup);
        other.importSync(backup);

        assertEquals(data.settings(), new TestData(directory.resolve("to")).settings());
        assertEquals(Optional.of(sync), new TestData(directory.resolve("to")).sync());
        assertEquals(data.hosts().hosts(), new TestData(directory.resolve("to")).hosts().hosts());
        assertEquals(1, otherData.hostChanges);
        otherVault.lock();
        otherVault.unlock(PASSWORD);
        assertEquals(Set.of(login, key), new HashSet<>(otherVault.credentials().orElseThrow()));
    }

    @Test
    void keepsOrReplacesWhatIsAlreadyThereAndNeverRemovesAnything() throws Exception {
        var backup = service.create(ALL);
        var changedLogin = new PasswordCredential(login.id(), "nuova", "anna", new Secret("nuova"));
        var own = new PasswordCredential(UUID.randomUUID(), "mia", "anna", new Secret("mia"));
        var changedHost = host(bastion.id(), "bastion nuovo", null, null);
        var ownHost = host(UUID.randomUUID(), "mio", null, null);
        otherVault.create(OTHER_PASSWORD);
        otherVault.addAll(List.of(changedLogin, own));
        otherData.hosts().addAll(List.of(changedHost, ownHost));

        other.check(backup, ALL, false);
        assertEquals(1, other.importCredentials(backup, PASSWORD, false));
        assertEquals(1, other.importHosts(backup, false));
        assertEquals(Set.of(changedLogin, own, key), new HashSet<>(otherVault.credentials().orElseThrow()));
        assertEquals(Set.of(changedHost, ownHost, web), new HashSet<>(otherData.hosts().hosts()));

        other.check(backup, ALL, true);
        assertEquals(2, other.importCredentials(backup, PASSWORD, true));
        assertEquals(2, other.importHosts(backup, true));
        assertEquals(Set.of(login, own, key), new HashSet<>(otherVault.credentials().orElseThrow()));
        assertEquals(Set.of(bastion, ownHost, web), new HashSet<>(otherData.hosts().hosts()));

        // The vault keeps its own password.
        otherVault.lock();
        assertThrows(IOException.class, () -> otherVault.unlock(PASSWORD));
        otherVault.unlock(OTHER_PASSWORD);
    }

    @Test
    void aWrongPasswordOrALockedVaultChangesNothing() throws Exception {
        var backup = service.create(ALL);
        assertThrows(IOException.class, () -> other.importCredentials(backup, "password-sbagliata", false));
        assertEquals(Vault.State.MISSING, otherVault.state());

        otherVault.create(OTHER_PASSWORD);
        assertThrows(IOException.class, () -> other.importCredentials(backup, "password-sbagliata", true));
        assertEquals(List.of(), otherVault.credentials().orElseThrow());

        otherVault.lock();
        assertThrows(IllegalArgumentException.class, () -> other.check(backup, ALL, false));
        assertThrows(IOException.class, () -> other.importCredentials(backup, PASSWORD, false));
        other.check(backup, new Parts(true, true, false, true), false);
    }

    /** Here the saved bastion needs a jump host, so the host in the backup would need two. */
    @Test
    void refusesHostsThatWouldNotBeValidBeforeChangingAnything() throws Exception {
        var backup = service.create(ALL);
        var gateway = host(UUID.randomUUID(), "gateway", null, null);
        otherData.hosts().addAll(List.of(gateway, host(bastion.id(), "bastion", gateway.id(), null)));
        var before = otherData.hosts().hosts();
        assertThrows(IllegalArgumentException.class, () -> other.check(backup, ALL, false));
        assertThrows(IllegalArgumentException.class, () -> other.importHosts(backup, false));
        assertEquals(before, otherData.hosts().hosts());
        assertEquals(before, new TestData(directory.resolve("to")).hosts().hosts());
        other.check(backup, ALL, true);
    }

    @Test
    void refusesToReplacePreferencesThatAreNotValid() throws Exception {
        var backup = service.create(ALL);
        Files.createDirectories(directory.resolve("to"));
        var broken = Files.writeString(directory.resolve("to/settings.json"), "{");
        assertThrows(IOException.class, () -> other.check(backup, ALL, false));
        assertThrows(IOException.class, () -> other.create(ALL));
        other.check(backup, new Parts(false, true, true, true), false);
        assertEquals("{", Files.readString(broken));
    }

    @Test
    void refusesToReplaceASyncThatIsNotValid() throws Exception {
        var backup = service.create(ALL);
        Files.createDirectories(directory.resolve("to"));
        var broken = Files.writeString(directory.resolve("to/sync.json"), "{");
        assertThrows(IOException.class, () -> other.check(backup, ALL, false));
        assertThrows(IOException.class, () -> other.importSync(backup));
        other.check(backup, new Parts(true, true, true, false), false);
        assertEquals("{", Files.readString(broken));
        assertFalse(other.hasSync());
        assertTrue(service.hasSync());
    }

    /** The versions before the synchronization refuse unknown parts, so without it nothing changes. */
    @Test
    void withoutTheSyncTheVersionsBeforeCanStillReadIt() throws Exception {
        service.create(new Parts(true, true, true, false)).save(file);
        var text = Files.readString(file);
        assertTrue(text.contains("\"version\" : 1"), text);
        assertFalse(text.contains("sync"), text);
        assertEquals(Optional.empty(), Backup.load(file).sync());
    }

    @Test
    void readsTheBackupsOfTessera() throws Exception {
        service.create(new Parts(false, true, false, false)).save(file);
        var old = directory.resolve("prova.tessera-backup");
        Files.writeString(old, Files.readString(file).replace("\"tessilla-backup\"", "\"tessera-backup\""));
        assertEquals(data.hosts().hosts(), Backup.load(old).hosts().orElseThrow());
    }

    @Test
    void exportsOnlyTheChosenParts() throws Exception {
        service.create(new Parts(false, true, false, false)).save(file);
        var backup = Backup.load(file);
        assertEquals(Optional.empty(), backup.settings());
        assertEquals(data.hosts().hosts(), backup.hosts().orElseThrow());
        assertEquals(Optional.empty(), backup.vault());
        assertEquals(Optional.empty(), backup.sync());
        assertEquals(Optional.of(sync), service.create(new Parts(false, false, false, true)).sync());
        assertThrows(IllegalArgumentException.class, () -> service.create(new Parts(false, false, false, false)));
        assertThrows(IllegalArgumentException.class, () -> other.create(new Parts(false, false, true, false)));
        // Nothing to synchronize there, so nothing to export.
        assertThrows(IllegalArgumentException.class, () -> other.create(new Parts(false, false, false, true)));
        assertThrows(IllegalArgumentException.class,
                () -> other.check(backup, new Parts(false, false, false, false), false));
    }

    @Test
    void replacesOnlyOtherBackups() throws Exception {
        var backup = service.create(ALL);
        backup.save(file);
        backup.save(file);
        var hosts = directory.resolve("from/profiles.json");
        var before = Files.readString(hosts);
        assertThrows(IOException.class, () -> backup.save(hosts));
        assertEquals(before, Files.readString(hosts));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "null", "[]", "{", "{}",
            "{\"type\":\"altro\",\"version\":1}",
            "{\"type\":\"tessilla-backup\",\"version\":1}",
            "{\"type\":\"tessilla-backup\",\"version\":3,\"hosts\":{\"version\":1,\"hosts\":[]}}",
            "{\"type\":\"tessilla-backup\",\"version\":2,\"sync\":{\"version\":1}}",
            "{\"type\":\"tessilla-backup\",\"version\":2,\"sync\":{\"version\":1,\"enabled\":true,"
                    + "\"url\":\"http://dav.example.test\",\"folder\":\"\",\"credential\":"
                    + "\"7d8f8a52-35a4-4f1c-9a3e-2d6b1f0c9e11\",\"intervalSeconds\":60}}",
            "{\"type\":\"tessilla-backup\",\"version\":1,\"hosts\":{\"version\":9,\"hosts\":[]}}",
            "{\"type\":\"tessilla-backup\",\"version\":1,\"hosts\":[]}",
            "{\"type\":\"tessilla-backup\",\"version\":1,\"settings\":{}}",
            "{\"type\":\"tessilla-backup\",\"version\":1,\"vault\":{\"version\":1}}",
            "{\"type\":\"tessilla-backup\",\"version\":1,\"hosts\":{\"version\":1,\"hosts\":[]},\"altro\":1}",
    })
    void refusesFilesThatAreNotValid(String text) throws Exception {
        Files.writeString(file, text);
        assertThrows(IOException.class, () -> Backup.load(file));
    }

    @Test
    void refusesFolders() {
        assertThrows(IOException.class, () -> Backup.load(directory));
    }

    private static HostProfile host(UUID id, String name, UUID jump, UUID credential) {
        return new HostProfile(id, name, "", "bastion.test", 22, "anna", AuthMethod.AUTO, "", jump, credential);
    }
}
