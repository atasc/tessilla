package app.tessilla.vault;

import java.time.Duration;
import java.time.InstantSource;
import java.util.concurrent.Executor;

/**
 * Locks the vault when the application is not used. Except for the notifications of the vault, it
 * works on one thread only, the one of the given executor.
 */
public final class AutoLock {

    private final Vault vault;
    private final IdleTimer timer;
    /** False until the timer has restarted after an unlock, so an old expiry cannot lock it again. */
    private boolean watching;

    public AutoLock(Vault vault, Duration limit, InstantSource clock, Executor thread) {
        this.vault = vault;
        timer = new IdleTimer(limit, clock);
        vault.onChange(() -> thread.execute(this::update));
    }

    /** Changes the limit, which also applies to the time already passed. */
    public void setLimit(Duration limit) {
        timer.setLimit(limit);
    }

    /** Records that the user did something. */
    public void touch() {
        timer.touch();
    }

    /** Locks the vault if the time has run out, and returns whether it did. Call it regularly. */
    public boolean check() {
        if (!watching || !timer.isExpired()) {
            return false;
        }
        watching = false;
        vault.lock();
        return true;
    }

    private void update() {
        boolean unlocked = vault.state() == Vault.State.UNLOCKED;
        if (unlocked) {
            timer.restart();
        }
        watching = unlocked;
    }
}
