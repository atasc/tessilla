package app.tessilla.terminal;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Output of a session. The output can end just before the program does. Waiting a moment at the
 * end lets the program finish by itself, and makes its exit code available.
 */
public final class EndAwareStream extends FilterInputStream {

    public static final long MAX_WAIT_MILLIS = 500;

    /** Waits for the end of the program, but no longer than {@link #MAX_WAIT_MILLIS}. */
    @FunctionalInterface
    public interface EndWaiter {
        void await() throws InterruptedException;
    }

    private final EndWaiter waiter;
    private boolean ended;

    public EndAwareStream(InputStream source, EndWaiter waiter) {
        super(source);
        this.waiter = waiter;
    }

    @Override
    public int read() throws IOException {
        return checkEnd(in.read());
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        return checkEnd(in.read(buffer, offset, length));
    }

    private int checkEnd(int result) {
        if (result < 0 && !ended) {
            ended = true;
            try {
                waiter.await();
            } catch (InterruptedException _) {
                // The session is being closed: do not wait any longer.
                Thread.currentThread().interrupt();
            }
        }
        return result;
    }
}
