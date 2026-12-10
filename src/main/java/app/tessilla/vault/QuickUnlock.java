package app.tessilla.vault;

import app.tessilla.storage.JsonStateFile;
import app.tessilla.storage.UserDirectories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static app.tessilla.i18n.Texts.tr;

/**
 * Unlocks the vault again with a finger, after the master password opened it once since Tessilla
 * started. The key stays only in memory: see {@link Vault#setQuickUnlock}.
 *
 * <p>The choice belongs to this computer, because it depends on its reader, so it is not among the
 * settings that are synchronized. After {@link #MAX_FAILURES} wrong fingers, only the master password
 * unlocks the vault. Thread-safe.
 */
public final class QuickUnlock {

    /** What the wait for a finger shows. The message is meant for the user. */
    public record Status(Kind kind, String message) {
    }

    public enum Kind {
        /** Waiting for a finger. */
        WAITING,
        /** The finger was not recognized; still waiting. */
        RETRY,
        /** No longer waiting: only the master password unlocks the vault. */
        STOPPED
    }

    static final int MAX_FAILURES = 3;
    private static final Logger LOG = LoggerFactory.getLogger(QuickUnlock.class);
    private static final int VERSION = 1;
    private static final long MAX_FILE_BYTES = 64 * 1024;

    private record Contents(int version, boolean enabled) {
    }

    private final JsonStateFile<Contents> state;
    private final Vault vault;
    private final FingerprintReader reader;
    private final List<Consumer<Status>> listeners = new CopyOnWriteArrayList<>();
    private boolean enabled;
    private int failures;
    private Status status;
    /** The thread that waits for a finger, or null. */
    private Thread worker;
    /** The last thread that was stopped: the next one waits until it frees the reader. */
    private Thread stopped;

    /** @param file where the choice is kept, or null to keep it only while Tessilla runs */
    public QuickUnlock(Vault vault, FingerprintReader reader, Path file) {
        this.vault = vault;
        this.reader = reader;
        state = new JsonStateFile<>(file, Contents.class, MAX_FILE_BYTES, LOG, "the quick unlock choice");
        enabled = load();
        vault.setQuickUnlock(enabled);
        // A vault opened in any way starts again with all the tries.
        vault.onChange(() -> {
            if (vault.state() == Vault.State.UNLOCKED) {
                synchronized (this) {
                    failures = 0;
                }
            }
        });
    }

    /** File in the user's state directory. */
    public static Path defaultFile() {
        return UserDirectories.state().resolve("quick-unlock.json");
    }

    public synchronized boolean isEnabled() {
        return enabled;
    }

    /** Turning it off forgets the key at once. */
    public void setEnabled(boolean enable) {
        synchronized (this) {
            if (enabled == enable) {
                return;
            }
            enabled = enable;
            vault.setQuickUnlock(enable);
            save();
        }
    }

    /** Whether there is a reader with a finger of the user. Slow: never on the JavaFX thread. */
    public boolean readerReady() {
        return reader.ready();
    }

    /** Whether a finger can unlock the vault now. */
    public synchronized boolean isAvailable() {
        return enabled && failures < MAX_FAILURES && vault.canUnlockQuickly();
    }

    /**
     * Waits for a finger until it unlocks the vault, which tells its own listeners, or until the
     * returned subscription is closed. Several waits share the reader. {@code listener} is called on
     * another thread, with the current status first. Nothing happens if {@link #isAvailable} is false.
     */
    public Vault.Subscription waitForFinger(Consumer<Status> listener) {
        Status current;
        synchronized (this) {
            if (!isAvailable()) {
                return () -> { };
            }
            listeners.add(listener);
            if (worker == null) {
                status = new Status(Kind.WAITING, tr("quickUnlock.waiting"));
                var previous = stopped;
                worker = Thread.ofPlatform().daemon().name("tessilla-fingerprint").start(() -> {
                    try {
                        if (previous != null) {
                            previous.join();
                        }
                    } catch (InterruptedException _) {
                        return;
                    }
                    waitForFinger();
                });
            }
            current = status;
        }
        listener.accept(current);
        return () -> stopWaiting(listener);
    }

    private void stopWaiting(Consumer<Status> listener) {
        synchronized (this) {
            listeners.remove(listener);
            if (listeners.isEmpty() && worker != null) {
                worker.interrupt();
                stopped = worker;
                worker = null;
            }
        }
    }

    private void waitForFinger() {
        var self = Thread.currentThread();
        try {
            while (!self.isInterrupted() && isAvailable()) {
                switch (reader.verify()) {
                    case MATCH -> {
                        try {
                            vault.unlockQuickly();
                        } catch (IOException e) {
                            stop(self, e.getMessage());
                        }
                        return;
                    }
                    case NO_MATCH -> {
                        int failed;
                        synchronized (this) {
                            failed = ++failures;
                        }
                        if (failed >= MAX_FAILURES) {
                            stop(self, tr("quickUnlock.tooManyFailures"));
                            return;
                        }
                        report(self, new Status(Kind.RETRY, tr("quickUnlock.retry")));
                    }
                    case UNAVAILABLE -> {
                        stop(self, tr("quickUnlock.unavailable"));
                        return;
                    }
                }
            }
        } catch (InterruptedException _) {
            // Nobody waits any longer.
        } finally {
            synchronized (this) {
                if (worker == self) {
                    worker = null;
                }
            }
        }
    }

    private void stop(Thread self, String message) {
        report(self, new Status(Kind.STOPPED, message));
    }

    /** Tells the listeners, unless a newer wait has replaced this one. */
    private void report(Thread self, Status next) {
        List<Consumer<Status>> notified;
        synchronized (this) {
            if (worker != self) {
                return;
            }
            status = next;
            notified = List.copyOf(listeners);
        }
        notified.forEach(listener -> listener.accept(next));
    }

    private boolean load() {
        return state.read(contents -> contents.version() == VERSION)
                .map(Contents::enabled).orElse(false);
    }

    private void save() {
        state.write(new Contents(VERSION, enabled));
    }
}
