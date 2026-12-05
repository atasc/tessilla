package app.tessera.vault;

import app.tessera.storage.PrivateFile;
import app.tessera.storage.UserDirectories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static app.tessera.i18n.Texts.tr;

/**
 * Unlocks the vault again with a finger, after the master password opened it once since Tessera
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

    private final JsonMapper json = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();
    private final Vault vault;
    private final FingerprintReader reader;
    /** Null to keep the choice only while Tessera runs. */
    private final Path file;
    private final List<Consumer<Status>> listeners = new CopyOnWriteArrayList<>();
    private boolean enabled;
    private int failures;
    private Status status;
    /** The thread that waits for a finger, or null. */
    private Thread worker;
    /** The last thread that was stopped: the next one waits until it frees the reader. */
    private Thread stopped;

    /** @param file where the choice is kept, or null to keep it only while Tessera runs */
    public QuickUnlock(Vault vault, FingerprintReader reader, Path file) {
        this.vault = vault;
        this.reader = reader;
        this.file = file;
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
                worker = Thread.ofPlatform().daemon().name("tessera-fingerprint").start(() -> {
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
        if (file == null || !Files.exists(file)) {
            return false;
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                throw new IOException("File too large");
            }
            var contents = json.readValue(Files.readAllBytes(file), Contents.class);
            if (contents == null || contents.version() != VERSION) {
                throw new IOException("Unsupported version or contents");
            }
            return contents.enabled();
        } catch (IOException | JacksonException | IllegalArgumentException e) {
            LOG.warn("Ignoring the quick unlock choice: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    private void save() {
        if (file == null) {
            return;
        }
        try {
            PrivateFile.replace(file, json.writeValueAsBytes(new Contents(VERSION, enabled)));
        } catch (IOException | JacksonException e) {
            LOG.warn("Could not save the quick unlock choice: {}", e.getClass().getSimpleName());
        }
    }
}
