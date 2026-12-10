package app.tessilla.vault;

import app.tessilla.vault.Vault.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutoLockTest {

    private static final String PASSWORD = "password-principale";

    @TempDir
    Path directory;

    /** Stands for the JavaFX thread, so the test decides when the notifications arrive. */
    private final Queue<Runnable> pending = new ArrayDeque<>();
    private Instant now = Instant.parse("2026-11-30T10:00:00Z");

    @Test
    void locksWhenUnusedAndNeverRightAfterUnlocking() throws Exception {
        var vault = TestVaults.at(directory.resolve("vault.json"));
        var lock = new AutoLock(vault, Duration.ofMinutes(15), () -> now, pending::add);
        vault.create(PASSWORD);
        deliver();
        pass(10);
        lock.touch();
        pass(10);
        assertFalse(lock.check());
        pass(5);
        assertTrue(lock.check());
        assertEquals(State.LOCKED, vault.state());
        deliver();

        // The old expiry must not lock the vault before the notification of the unlock arrives.
        pass(60);
        assertFalse(lock.check());
        vault.unlock(PASSWORD);
        assertFalse(lock.check());
        assertEquals(State.UNLOCKED, vault.state());
        deliver();
        pass(14);
        assertFalse(lock.check());

        // The first movement after a long suspension does not cancel the lock.
        pass(600);
        lock.touch();
        assertTrue(lock.check());
        assertEquals(State.LOCKED, vault.state());
    }

    private void pass(int minutes) {
        now = now.plus(Duration.ofMinutes(minutes));
    }

    private void deliver() {
        while (!pending.isEmpty()) {
            pending.remove().run();
        }
    }
}
