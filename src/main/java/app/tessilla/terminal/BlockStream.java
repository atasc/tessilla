package app.tessilla.terminal;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.Queue;

/**
 * Blocks of bytes on their way from a session to the screen. A thread of its own reads the session
 * and puts what arrives in a queue, so that a slow screen never holds the session back, and the
 * screen reads the blocks from here, <b>on one thread only</b>.
 *
 * <p>Whoever extends it decides what the screen sees: {@link #fetch()} waits for the next thing the
 * other thread produced and passes it on with {@link #add}, {@link #ended} or {@link #failed}. It
 * may pass on more blocks than arrived, fewer, or other bytes altogether, which is how the hint of
 * sudo and the changes of the mouse mode take their place in the output without the program
 * knowing.
 *
 * <p>Blocks that were already passed on are read before the end or a failure, so nothing the
 * session wrote is lost because of how it stopped.
 */
abstract class BlockStream extends InputStream {

    /** What the session is read into at a time. */
    protected static final int BUFFER_BYTES = 16 * 1024;

    private final Queue<byte[]> ready = new ArrayDeque<>();
    private byte[] current = new byte[0];
    private int position;
    private boolean ended;
    private IOException failure;

    /**
     * Waits until there is something to pass on, then calls {@link #add}, {@link #ended} or
     * {@link #failed} at least once. Called only on the thread that reads this stream, and only
     * when nothing is left to read.
     */
    protected abstract void fetch() throws IOException;

    /** Adds a block for the screen to read, after the ones already added. */
    protected final void add(byte[] block) {
        ready.add(block);
    }

    /** The session wrote everything it had. */
    protected final void ended() {
        ended = true;
    }

    /** The session could not be read. The blocks already added are read first. */
    protected final void failed(IOException problem) {
        failure = problem;
    }

    /** Takes the next item of a queue, turning the interruption of the thread into an end of file. */
    protected static <T> T take(java.util.concurrent.BlockingQueue<T> items) throws IOException {
        try {
            return items.take();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Closed");
        }
    }

    /**
     * Reads {@code source} until it ends and hands each block to {@code blocks}, on a thread of its
     * own. Closing the session ends its output, and this thread with it, after the last bytes.
     */
    protected static void copyInto(InputStream source, String threadName, Blocks blocks) {
        Thread.ofPlatform().daemon().name(threadName).start(() -> {
            var buffer = new byte[BUFFER_BYTES];
            try {
                while (true) {
                    int count = source.read(buffer);
                    if (count < 0) {
                        break;
                    }
                    if (count > 0) {
                        blocks.arrived(java.util.Arrays.copyOf(buffer, count));
                    }
                }
                blocks.end();
            } catch (InterruptedIOException _) {
                blocks.end();
            } catch (IOException e) {
                blocks.failure(e);
            }
        });
    }

    /** Where {@link #copyInto} puts what it read, on the thread that reads the session. */
    protected interface Blocks {

        void arrived(byte[] block);

        void end();

        void failure(IOException problem);
    }

    @Override
    public int read() throws IOException {
        var one = new byte[1];
        int count = read(one, 0, 1);
        return count < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] target, int offset, int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        while (position >= current.length) {
            if (!ready.isEmpty()) {
                current = ready.remove();
                position = 0;
                continue;
            }
            if (failure != null) {
                throw failure;
            }
            if (ended) {
                return -1;
            }
            fetch();
        }
        int count = Math.min(length, current.length - position);
        System.arraycopy(current, position, target, offset, count);
        position += count;
        return count;
    }

    @Override
    public int available() {
        return current.length - position;
    }

    /** Stops the reading. What closes the session, if anything, is up to whoever extends this. */
    @Override
    public void close() throws IOException {
        ended = true;
    }
}
