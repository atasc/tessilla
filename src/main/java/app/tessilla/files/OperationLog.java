package app.tessilla.files;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;

import static app.tessilla.i18n.Texts.tr;

/**
 * The operations on the files of one terminal, and how they ended. It is only kept in memory, and
 * never contains passwords or the contents of files. Thread-safe.
 */
public final class OperationLog {

    /** The oldest operations are forgotten first. */
    static final int MAX_ENTRIES = 5_000;

    public enum Outcome { RUNNING, DONE, SKIPPED, STOPPED, FAILED }

    /**
     * @param target   the file or folder, or an empty string
     * @param detail   the problem or other information, or an empty string
     * @param duration zero while it is running
     */
    public record Entry(long number, Instant started, String action, String target, Outcome outcome, String detail,
                        Duration duration) {
    }

    /** Something that gives a result. */
    @FunctionalInterface
    public interface Work<T, E extends Exception> {
        T run() throws E;
    }

    /** Something without a result. */
    @FunctionalInterface
    public interface Action<E extends Exception> {
        void run() throws E;
    }

    /** An operation that has started. */
    public final class Operation {

        private final long number;
        private final long startTime = System.nanoTime();

        private Operation(long number) {
            this.number = number;
        }

        public void end(Outcome outcome, String detail) {
            var duration = Duration.ofNanos(System.nanoTime() - startTime);
            synchronized (OperationLog.this) {
                // Does nothing if the operation was forgotten in the meantime.
                if (entries.computeIfPresent(number, (_, entry) -> new Entry(number, entry.started(), entry.action(),
                        entry.target(), outcome, RemoteFile.visible(detail), duration)) != null) {
                    version++;
                }
            }
        }
    }

    private final SequencedMap<Long, Entry> entries = new LinkedHashMap<>();
    private long last;
    private long version;

    /** Adds an operation, which must be ended later. */
    public synchronized Operation start(String action, String target) {
        var number = ++last;
        // The server chooses some of the names.
        entries.put(number, new Entry(number, Instant.now(), action, RemoteFile.visible(target), Outcome.RUNNING, "",
                Duration.ZERO));
        if (entries.size() > MAX_ENTRIES) {
            entries.pollFirstEntry();
        }
        version++;
        return new Operation(number);
    }

    /** Adds an operation while it runs. It fails if it throws an exception, which is thrown again. */
    public <T, E extends Exception> T get(String action, String target, Work<T, E> work) throws E {
        var operation = start(action, target);
        boolean ended = false;
        try {
            var result = work.run();
            operation.end(Outcome.DONE, "");
            ended = true;
            return result;
        } catch (Exception e) {
            operation.end(Outcome.FAILED, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            ended = true;
            throw e;
        } finally {
            if (!ended) {
                operation.end(Outcome.FAILED, tr("operationLog.internalError"));
            }
        }
    }

    /** Like {@link #get}, without a result. */
    public <E extends Exception> void run(String action, String target, Action<E> work) throws E {
        this.<Boolean, E>get(action, target, () -> {
            work.run();
            return true;
        });
    }

    /** The operations, from the first one. */
    public synchronized List<Entry> entries() {
        return List.copyOf(entries.values());
    }

    /** Changes when the operations do. */
    public synchronized long version() {
        return version;
    }

    /** Forgets every operation that has ended. */
    public synchronized void clear() {
        entries.values().removeIf(entry -> entry.outcome() != Outcome.RUNNING);
        version++;
    }
}
