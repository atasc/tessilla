package app.tessilla.vault;

import app.tessilla.testing.Fx;
import app.tessilla.vault.FingerprintReader.Result;
import app.tessilla.vault.QuickUnlock.Kind;
import app.tessilla.vault.Vault.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class QuickUnlockTest {

    private static final String PASSWORD = "password-principale";

    @TempDir
    Path directory;

    private Path vaultFile;
    private Vault vault;
    private final FakeFingerprintReader reader = new FakeFingerprintReader();

    @BeforeEach
    void setUp() throws Exception {
        vaultFile = directory.resolve("vault.json");
        vault = TestVaults.at(vaultFile);
        vault.create(PASSWORD);
    }

    @Test
    void theVaultKeepsTheKeyOnlyWhenAsked() throws Exception {
        vault.lock();
        assertFalse(vault.canUnlockQuickly());
        assertEquals("Il vault si apre con la password principale",
                assertThrows(VaultException.class, vault::unlockQuickly).getMessage());

        vault.setQuickUnlock(true);
        vault.unlock(PASSWORD);
        assertFalse(vault.canUnlockQuickly(), "unlocked: nothing to unlock");
        vault.lock();
        assertTrue(vault.canUnlockQuickly());
        vault.unlockQuickly();
        assertEquals(State.UNLOCKED, vault.state());

        // Locking again keeps it again; closing Tessilla forgets it.
        vault.lock();
        vault.forgetQuickUnlock();
        assertFalse(vault.canUnlockQuickly());

        // Turning it off forgets it at once.
        vault.unlock(PASSWORD);
        vault.lock();
        vault.setQuickUnlock(false);
        assertFalse(vault.canUnlockQuickly());

        // A vault reopened after a restart needs the password.
        vault.setQuickUnlock(true);
        vault.unlock(PASSWORD);
        vault.lock();
        var restarted = TestVaults.at(vaultFile);
        restarted.setQuickUnlock(true);
        assertFalse(restarted.canUnlockQuickly());
    }

    @Test
    void aPasswordChangedElsewhereNeedsThePassword() throws Exception {
        vault.setQuickUnlock(true);
        vault.lock();
        vault.unlock(PASSWORD);
        vault.lock();
        var other = TestVaults.at(vaultFile);
        other.unlock(PASSWORD);
        other.changePassword(PASSWORD, "nuova-password-principale");
        assertTrue(vault.canUnlockQuickly());
        assertEquals("La password principale è cambiata: usala per sbloccare il vault",
                assertThrows(VaultException.class, vault::unlockQuickly).getMessage());
        assertFalse(vault.canUnlockQuickly());
        assertEquals(State.LOCKED, vault.state());

        // Changed here, the new key is kept at the next lock.
        vault.unlock("nuova-password-principale");
        vault.changePassword("nuova-password-principale", PASSWORD);
        vault.lock();
        vault.unlockQuickly();
        assertEquals(State.UNLOCKED, vault.state());
    }

    @Test
    void aFingerUnlocksTheVaultAndTheChoiceIsSaved() throws Exception {
        var choice = directory.resolve("state/quick-unlock.json");
        var quick = new QuickUnlock(vault, reader, choice);
        assertFalse(quick.isEnabled());
        vault.lock();
        assertFalse(quick.isAvailable());
        vault.unlock(PASSWORD);

        quick.setEnabled(true);
        assertTrue(Files.readString(choice).contains("\"enabled\" : true"), Files.readString(choice));
        assertTrue(new QuickUnlock(TestVaults.at(vaultFile), reader, choice).isEnabled());
        vault.lock();
        assertTrue(quick.isAvailable());

        var statuses = new CopyOnWriteArrayList<QuickUnlock.Status>();
        // Two questions share the reader.
        try (var _ = quick.waitForFinger(statuses::add); var _ = quick.waitForFinger(_ -> { })) {
            assertTrue(Fx.waitUntil(() -> reader.waiting.get() == 1, 5_000));
            assertEquals(new QuickUnlock.Status(Kind.WAITING, "Appoggia il dito sul lettore"), statuses.getFirst());
            reader.touch(Result.NO_MATCH);
            assertTrue(Fx.waitUntil(() -> statuses.size() == 2 && reader.waiting.get() == 1, 5_000));
            assertEquals(Kind.RETRY, statuses.getLast().kind());
            reader.touch(Result.MATCH);
            assertTrue(Fx.waitUntil(() -> vault.state() == State.UNLOCKED, 5_000));
        }
        assertEquals(2, reader.verified.get());

        quick.setEnabled(false);
        assertTrue(Files.readString(choice).contains("\"enabled\" : false"));
        vault.lock();
        assertFalse(quick.isAvailable());
        assertFalse(vault.canUnlockQuickly());
    }

    @Test
    void afterTooManyWrongFingersOnlyThePasswordWorks() throws Exception {
        var quick = new QuickUnlock(vault, reader, null);
        quick.setEnabled(true);
        vault.lock();
        var statuses = new CopyOnWriteArrayList<QuickUnlock.Status>();
        try (var _ = quick.waitForFinger(statuses::add)) {
            for (int i = 0; i < QuickUnlock.MAX_FAILURES; i++) {
                reader.touch(Result.NO_MATCH);
            }
            assertTrue(Fx.waitUntil(() -> !statuses.isEmpty() && statuses.getLast().kind() == Kind.STOPPED, 5_000));
            assertEquals("Troppi tentativi: usa la password principale", statuses.getLast().message());
        }
        assertFalse(quick.isAvailable());
        // A new question does not wait for a finger.
        var later = new CopyOnWriteArrayList<QuickUnlock.Status>();
        quick.waitForFinger(later::add).close();
        assertEquals(List.of(), later);
        assertEquals(QuickUnlock.MAX_FAILURES, reader.verified.get());

        // The password gives all the tries back.
        vault.unlock(PASSWORD);
        vault.lock();
        assertTrue(quick.isAvailable());
    }

    @Test
    void closingTheQuestionsFreesTheReader() throws Exception {
        var quick = new QuickUnlock(vault, reader, null);
        quick.setEnabled(true);
        vault.lock();
        var first = quick.waitForFinger(_ -> { });
        assertTrue(Fx.waitUntil(() -> reader.waiting.get() == 1, 5_000));
        first.close();
        assertTrue(Fx.waitUntil(() -> reader.waiting.get() == 0, 5_000));

        var statuses = new CopyOnWriteArrayList<QuickUnlock.Status>();
        try (var _ = quick.waitForFinger(statuses::add)) {
            assertTrue(Fx.waitUntil(() -> reader.waiting.get() == 1, 5_000));
            reader.touch(Result.UNAVAILABLE);
            assertTrue(Fx.waitUntil(() -> statuses.getLast().kind() == Kind.STOPPED, 5_000));
            assertEquals("Il lettore di impronte non risponde: usa la password principale",
                    statuses.getLast().message());
        }
        // A broken reader is no wrong finger: the next question tries again.
        assertTrue(quick.isAvailable());
        assertEquals(State.LOCKED, vault.state());
    }

    @Test
    void aDamagedChoiceIsIgnored() throws Exception {
        var choice = directory.resolve("quick-unlock.json");
        Files.writeString(choice, "{\"version\": 9, \"enabled\": true}");
        assertFalse(new QuickUnlock(vault, reader, choice).isEnabled());
        Files.writeString(choice, "non è json");
        assertFalse(new QuickUnlock(vault, reader, choice).isEnabled());
    }
}
