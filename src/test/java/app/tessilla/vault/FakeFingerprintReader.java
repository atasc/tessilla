package app.tessilla.vault;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

/** A reader without hardware: each {@link #touch} is a finger on it. */
public final class FakeFingerprintReader implements FingerprintReader {

    public volatile boolean ready = true;
    /** Calls of {@link #verify} still waiting for a finger. */
    public final AtomicInteger waiting = new AtomicInteger();
    /** Calls of {@link #verify} so far. */
    public final AtomicInteger verified = new AtomicInteger();
    private final LinkedBlockingQueue<Result> fingers = new LinkedBlockingQueue<>();

    public void touch(Result result) {
        fingers.add(result);
    }

    @Override
    public boolean ready() {
        return ready;
    }

    @Override
    public Result verify() throws InterruptedException {
        verified.incrementAndGet();
        waiting.incrementAndGet();
        try {
            return fingers.take();
        } finally {
            waiting.decrementAndGet();
        }
    }
}
