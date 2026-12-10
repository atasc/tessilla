package app.tessilla.sync;

import app.tessilla.settings.ColorSettings;
import app.tessilla.settings.Settings;
import app.tessilla.settings.SettingsStore;
import app.tessilla.settings.TerminalColors;
import app.tessilla.settings.Theme;
import app.tessilla.sync.CloudSync.Plan;
import app.tessilla.sync.CloudSync.State;
import app.tessilla.terminal.ColorSchemes;
import app.tessilla.testing.WebDavServer;
import app.tessilla.vault.Credential.KeyCredential;
import app.tessilla.vault.Credential.PasswordCredential;
import app.tessilla.vault.Secret;
import app.tessilla.vault.TestVaults;
import app.tessilla.vault.Vault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every computer has its own files, and all of them use one server. */
@Timeout(60)
class CloudSyncTest {

    private static final String MASTER = "password-principale";
    private static final String PASSWORD = "segretà:con due punti";
    private static final String FILE = "/Le%20mie%20app/Tessilla/" + SyncSettings.FILE_NAME;
    private static final Settings FIRST = settings(11);
    private static final Settings SECOND = settings(12);
    private static final Settings THIRD = settings(13).withColors(ColorSettings.DEFAULT
            .withScheme(true, ColorSchemes.community().getFirst())
            .withCustom(List.of(new TerminalColors("Città", "#ffffff", "#000000", "#ff0000",
                    ColorSchemes.TESSILLA_DARK.colors())))
            .withPalette(true, true));

    @TempDir
    Path directory;

    private final List<Computer> computers = new ArrayList<>();
    private WebDavServer server;

    private final class Computer implements CloudSync.Data {

        private final LinkedBlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
        private final UUID credential = UUID.randomUUID();
        private final Path folder;
        private final SyncStore store;
        private final Vault vault;
        private CloudSync sync;
        private Settings settings;
        private boolean editing;

        private Computer(String name, Settings settings) throws IOException {
            this.settings = settings;
            folder = Files.createDirectory(directory.resolve(name));
            store = new SyncStore(folder.resolve("sync.json"), folder.resolve("sync-state.json"));
            vault = TestVaults.at(folder.resolve("vault.json"));
            vault.create(MASTER);
            vault.save(new PasswordCredential(credential, "cloud", "anna", new Secret(PASSWORD)));
            restart();
            sync.configure(config(credential));
            computers.add(this);
        }

        private void restart() {
            sync = new CloudSync(store, vault, this, tasks::add);
        }

        private SyncSettings config(UUID login) {
            return new SyncSettings(true, server.url() + "/", "Le mie app//Tessilla/", login, 60);
        }

        /** Synchronizes and waits for the end. */
        private State run() throws InterruptedException {
            sync.syncNow();
            return finish();
        }

        private State finish() throws InterruptedException {
            while (sync.status().state() == State.RUNNING) {
                var task = tasks.poll(20, TimeUnit.SECONDS);
                assertNotEquals(null, task, "no answer");
                task.run();
            }
            return sync.status().state();
        }

        private String message() {
            return sync.status().message();
        }

        @Override
        public Settings settings() {
            return settings;
        }

        @Override
        public void apply(Settings changed) {
            settings = changed;
        }

        @Override
        public boolean isEditing() {
            return editing;
        }
    }

    @BeforeEach
    void start() throws IOException {
        server = new WebDavServer("anna", PASSWORD);
    }

    @AfterEach
    void stop() {
        computers.forEach(computer -> computer.sync.close());
        server.close();
    }

    private static Settings settings(int fontSize) {
        return new Settings("", fontSize, 15, true, Theme.DARK, Settings.defaultShortcuts());
    }

    private Settings remote() throws IOException {
        return SettingsStore.parse(server.files.get(FILE), Path.of("remote"));
    }

    @ParameterizedTest
    @CsvSource({"1,1,1,NOTHING", "1,1,,NOTHING", "1,1,2,NOTHING", "2,1,1,UPLOAD", "1,2,1,DOWNLOAD", "2,3,1,CONFLICT",
            "1,2,,CONFLICT", "1,,,UPLOAD", "1,,1,UPLOAD"})
    void changesOnlyTheSideThatIsOld(Integer local, Integer remote, Integer last, Plan expected) {
        assertEquals(expected, CloudSync.plan(settings(10 + local),
                Optional.ofNullable(remote).map(size -> settings(10 + size)),
                Optional.ofNullable(last).map(size -> settings(10 + size))));
    }

    @Test
    void keepsTwoComputersTheSame() throws Exception {
        var one = new Computer("one", FIRST);
        assertEquals(State.DONE, one.run(), one.message());
        assertEquals(FIRST, remote());
        assertTrue(server.folders.contains("/Le%20mie%20app/Tessilla/"));
        int saves = saves();
        assertEquals(State.DONE, one.run());
        assertEquals(saves, saves(), "nothing has changed");

        // Nothing is known about the other computer, so its preferences may be important.
        var two = new Computer("two", SECOND);
        assertEquals(State.CONFLICT, two.run());
        assertTrue(two.sync.status().canUseRemote());
        assertEquals(SECOND, two.settings);
        assertEquals(FIRST, remote());
        assertFalse(Files.exists(two.sync.backupFile()));
        two.sync.useRemote();
        assertEquals(State.DONE, two.finish(), two.message());
        assertEquals(FIRST, two.settings);
        assertEquals(SECOND, SettingsStore.parse(Files.readAllBytes(two.sync.backupFile()), two.sync.backupFile()));

        // From now on, each change reaches the other computer, also after a restart.
        one.settings = THIRD;
        assertEquals(State.DONE, one.run());
        two.restart();
        assertEquals(State.DONE, two.run());
        assertEquals(THIRD, two.settings);
        two.settings = SECOND;
        assertEquals(State.DONE, two.run());
        assertEquals(State.DONE, one.run());
        assertEquals(SECOND, one.settings);

        // Both change: the choice is about what the user saw.
        one.settings = FIRST;
        two.settings = THIRD;
        assertEquals(State.DONE, one.run());
        assertEquals(State.CONFLICT, two.run());
        assertEquals(THIRD, two.settings);
        one.settings = settings(20);
        assertEquals(State.DONE, one.run());
        two.sync.keepLocal();
        assertEquals(State.CONFLICT, two.finish(), "the cloud has changed again");
        assertEquals(settings(20), remote());
        two.sync.keepLocal();
        assertEquals(State.DONE, two.finish());
        assertEquals(THIRD, remote());
        assertTrue(server.authorizations.stream().distinct().count() == 1);
    }

    private int saves() {
        return (int) server.requests.stream().filter(request -> request.startsWith("PUT")).count();
    }

    /** Another computer saves at the worst moment. */
    @ParameterizedTest
    @ValueSource(strings = {"strong", "weak", "none", "ignored"})
    void neverReplacesAVersionItHasNotSeen(String kind) throws Exception {
        server.tagPrefix = switch (kind) {
            case "weak" -> "W/\"";
            case "none" -> null;
            default -> "\"";
        };
        server.conditions = !kind.equals("ignored");
        var one = new Computer("one", FIRST);
        assertEquals(State.DONE, one.run(), one.message());
        one.settings = SECOND;
        assertEquals(State.DONE, one.run(), one.message());

        one.settings = FIRST;
        var other = SettingsStore.format(THIRD);
        if (kind.equals("strong")) {
            // Between the last check and the save: only the server can notice it.
            server.beforeSave = () -> server.files.put(FILE, other);
            assertEquals(State.FAILED, one.run());
            assertTrue(one.message().contains("nel frattempo"), one.message());
            server.beforeSave = () -> { };
        } else {
            server.files.put(FILE, other);
        }
        assertArrayEquals(other, server.files.get(FILE));
        assertEquals(State.CONFLICT, one.run());
        assertArrayEquals(other, server.files.get(FILE));
        assertEquals(FIRST, one.settings);
    }

    @Test
    void checksTheFileAgainBeforeReplacingIt() throws Exception {
        server.conditions = false;
        server.folders.add("/a/");
        var config = new SyncSettings(true, server.url(), "a", UUID.randomUUID(), 60);
        server.files.put("/a/" + SyncSettings.FILE_NAME, new byte[]{1});
        try (var file = new WebDavFile(config.file(), config.folders(), "anna", new Secret(PASSWORD))) {
            var seen = file.read();
            server.files.put("/a/" + SyncSettings.FILE_NAME, new byte[]{2});
            assertEquals(SyncException.Kind.CHANGED,
                    assertThrows(SyncException.class, () -> file.write(new byte[]{3}, seen)).kind());
            assertEquals(SyncException.Kind.CHANGED,
                    assertThrows(SyncException.class, () -> file.write(new byte[]{3}, Optional.empty())).kind());
        }
        assertArrayEquals(new byte[]{2}, server.files.get("/a/" + SyncSettings.FILE_NAME));
        assertEquals(0, saves());
    }

    @Test
    void invalidPreferencesInTheCloudCanOnlyBeReplaced() throws Exception {
        var one = new Computer("one", FIRST);
        one.run();
        for (var contents : List.of("", "<html>Accedi</html>", "null", "{\"version\":999}")) {
            server.files.put(FILE, contents.getBytes(StandardCharsets.UTF_8));
            assertEquals(State.CONFLICT, one.run(), contents);
            assertFalse(one.sync.status().canUseRemote());
            one.sync.useRemote();
            assertEquals(State.CONFLICT, one.sync.status().state());
            assertEquals(FIRST, one.settings);
            assertEquals(contents, new String(server.files.get(FILE), StandardCharsets.UTF_8));
        }
        one.sync.keepLocal();
        assertEquals(State.DONE, one.finish(), one.message());
        assertEquals(FIRST, remote());
    }

    @Test
    void noticesASaveThatLosesData() throws Exception {
        server.truncates = true;
        var one = new Computer("one", FIRST);
        assertEquals(State.FAILED, one.run());
        assertTrue(one.message().contains("correttamente"), one.message());
        assertEquals(Optional.empty(), one.store.last(one.config(one.credential).place()));
    }

    @Test
    void neverSendsThePasswordToAnotherServer() throws Exception {
        try (var other = new WebDavServer("anna", PASSWORD)) {
            var one = new Computer("one", FIRST);
            for (int redirect : List.of(301, 302, 307, 308)) {
                server.status = redirect;
                server.location = other.url() + FILE;
                assertEquals(State.FAILED, one.run());
                assertTrue(one.message().contains("altro indirizzo"), one.message());
            }
            assertEquals(List.of(), other.requests);
        }
    }

    @Test
    void refusesTooMuchDataAndServersThatDoNotExist() throws Exception {
        var one = new Computer("one", FIRST);
        server.files.put(FILE, new byte[2 * 1024 * 1024]);
        assertEquals(State.FAILED, one.run());
        assertEquals(FIRST, one.settings);
        server.close();
        assertEquals(State.FAILED, one.run());
        assertFalse(one.message().contains(PASSWORD));
    }

    @Test
    void afterARefusalOnlyTheUserCanTryAgain() throws Exception {
        var one = new Computer("one", FIRST);
        one.vault.save(new PasswordCredential(one.credential, "cloud", "anna", new Secret("sbagliata")));
        one.sync.tick(Duration.ofSeconds(1));
        assertEquals(State.FAILED, one.finish());
        assertTrue(one.message().contains("sospesa"), one.message());
        assertEquals(1, server.requests.size(), "one wrong password must be one attempt");
        one.sync.tick(Duration.ofDays(1));
        assertEquals(1, server.requests.size());

        one.vault.save(new PasswordCredential(one.credential, "cloud", "anna", new Secret(PASSWORD)));
        assertEquals(State.DONE, one.run());
        int before = server.requests.size();
        one.sync.tick(Duration.ofDays(2));
        assertEquals(State.DONE, one.finish());
        assertTrue(server.requests.size() > before, "it must be automatic again");
    }

    @Test
    void runsOnlyWhenItIsTimeAndTheVaultIsUnlocked() throws Exception {
        var one = new Computer("one", FIRST);
        one.vault.lock();
        one.sync.tick(Duration.ofSeconds(-100));
        assertEquals(State.LOCKED, one.sync.status().state());
        assertEquals(State.LOCKED, one.run());
        assertEquals(List.of(), server.requests);

        one.vault.unlock(MASTER);
        one.sync.tick(Duration.ofSeconds(-99));
        assertEquals(State.DONE, one.finish());
        int requests = server.requests.size();
        one.sync.tick(Duration.ofSeconds(-40));
        assertEquals(State.DONE, one.sync.status().state());
        assertEquals(requests, server.requests.size());
        one.sync.tick(Duration.ofSeconds(-39));
        assertEquals(State.RUNNING, one.sync.status().state());
        one.finish();

        var off = one.config(one.credential);
        one.sync.configure(new SyncSettings(false, off.url(), off.folder(), off.credential(), 60));
        requests = server.requests.size();
        one.sync.tick(Duration.ofDays(1));
        assertEquals(requests, server.requests.size());
        assertEquals(State.DONE, one.run(), "by hand it works even if it is off");

        // A conflict waits for the user, without more requests.
        one.sync.configure(off);
        one.settings = SECOND;
        server.files.put(FILE, SettingsStore.format(THIRD));
        assertEquals(State.CONFLICT, one.run());
        requests = server.requests.size();
        one.sync.tick(Duration.ofDays(2));
        assertEquals(requests, server.requests.size());
        one.vault.lock();
        one.sync.keepLocal();
        assertEquals(State.CONFLICT, one.sync.status().state(), "a locked vault must not hide the conflict");
        one.vault.unlock(MASTER);
        one.sync.keepLocal();
        assertEquals(State.DONE, one.finish());
    }

    @Test
    void changesMadeDuringADownloadAreNotLost() throws Exception {
        var one = new Computer("one", FIRST);
        one.run();
        server.files.put(FILE, SettingsStore.format(SECOND));

        // The form has changes that are not saved yet.
        one.editing = true;
        assertEquals(State.FAILED, one.run());
        assertTrue(one.message().contains("schede Preferenze"), one.message());
        assertEquals(FIRST, one.settings);
        one.editing = false;

        // The preferences are saved while the server is answering.
        one.sync.syncNow();
        one.settings = THIRD;
        assertEquals(State.FAILED, one.finish());
        assertEquals(THIRD, one.settings);
        assertEquals(State.CONFLICT, one.run());
        assertEquals(SECOND, remote());
    }

    @Test
    void anotherAccountOrPlaceIsAlwaysCompared() throws Exception {
        var one = new Computer("one", FIRST);
        one.run();
        server.files.put(FILE, SettingsStore.format(SECOND));
        var other = UUID.randomUUID();
        one.vault.save(new PasswordCredential(other, "altro", "anna", new Secret(PASSWORD)));
        one.sync.configure(one.config(other));
        assertEquals(State.CONFLICT, one.run());
        assertEquals(FIRST, one.settings);

        for (var wrong : List.of(UUID.randomUUID(), addKey(one.vault))) {
            one.sync.configure(one.config(wrong));
            int requests = server.requests.size();
            assertEquals(State.FAILED, one.run());
            assertTrue(one.message().contains("credenziale"), one.message());
            assertEquals(requests, server.requests.size());
        }
    }

    private static UUID addKey(Vault vault) throws IOException {
        var id = UUID.randomUUID();
        vault.save(new KeyCredential(id, "chiave", "anna", "~/.ssh/id", new Secret("")));
        return id;
    }

    /** Answers to an old configuration must not change anything. */
    @Test
    void ignoresAnswersAfterItWasRemovedOrClosed() throws Exception {
        var one = new Computer("one", FIRST);
        one.run();
        server.files.put(FILE, SettingsStore.format(SECOND));
        one.sync.syncNow();
        one.sync.remove();
        one.tasks.poll(20, TimeUnit.SECONDS).run();
        assertEquals(FIRST, one.settings);
        assertEquals(Optional.empty(), one.sync.config());
        assertEquals(State.IDLE, one.sync.status().state());
        assertFalse(Files.exists(one.folder.resolve("sync.json")) || Files.exists(one.folder.resolve("sync-state.json")));
        assertEquals(SECOND, remote(), "the file in the cloud must stay");

        one.sync.configure(one.config(one.credential));
        one.sync.syncNow();
        one.sync.close();
        one.tasks.poll(20, TimeUnit.SECONDS).run();
        assertEquals(FIRST, one.settings);
    }

    @Test
    void filesContainNoSecretsAndDamagedOnesAreSafe() throws Exception {
        var one = new Computer("one", FIRST);
        one.run();
        for (var name : List.of("sync.json", "sync-state.json")) {
            var file = one.folder.resolve(name);
            var text = Files.readString(file);
            assertFalse(text.contains(PASSWORD) || text.contains("anna"), name);
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        }
        assertFalse(new String(server.files.get(FILE), StandardCharsets.UTF_8).contains("anna"));

        // Without the last preferences, different ones are a conflict.
        Files.writeString(one.folder.resolve("sync-state.json"), "{");
        server.files.put(FILE, SettingsStore.format(SECOND));
        assertEquals(State.CONFLICT, one.run());

        Files.writeString(one.folder.resolve("sync.json"), "{");
        one.restart();
        assertEquals(State.FAILED, one.sync.status().state());
        assertEquals(Optional.empty(), one.sync.config());
        assertThrows(IOException.class, () -> one.sync.configure(one.config(one.credential)));
        assertThrows(IOException.class, one.sync::remove);
        assertEquals("{", Files.readString(one.folder.resolve("sync.json")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "webdav.test", "ftp://a.test", "http://webdav.test", "http://127.0.0.1.test",
            "https://anna:x@a.test", "https://a.test/?a=b", "https://a.test/#x", "https://", "https://a b.test"})
    void refusesUnsafeAddresses(String url) {
        assertThrows(IllegalArgumentException.class, () -> new SyncSettings(true, url, "a", UUID.randomUUID(), 60));
    }

    @Test
    void buildsAddressesSafely() {
        var id = UUID.randomUUID();
        assertEquals("https://a.test:8443/dav/x%20y/caff%C3%A8%3F/" + SyncSettings.FILE_NAME,
                new SyncSettings(true, " https://a.test:8443/dav/ ", "/x y//caffè?/", id, 60).file().toString());
        assertEquals("https://a.test/" + SyncSettings.FILE_NAME,
                new SyncSettings(true, "https://a.test", "", id, 60).file().toString());
        for (var folder : List.of("..", "a/../b", "./a", "a\\b", "a\nb")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new SyncSettings(true, "https://a.test", folder, id, 60), folder);
        }
        assertThrows(IllegalArgumentException.class, () -> new SyncSettings(true, "https://a.test", "", null, 60));
        assertThrows(IllegalArgumentException.class, () -> new SyncSettings(true, "https://a.test", "", id, 19));
    }
}
