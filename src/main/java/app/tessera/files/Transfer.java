package app.tessera.files;

import java.util.concurrent.atomic.AtomicBoolean;

/** An upload or a download, possibly of several files. Can be read from any thread. */
public final class Transfer {

    public enum Direction { UPLOAD, DOWNLOAD }

    public enum State { WAITING, RUNNING, DONE, FAILED, CANCELLED }

    /** What to do with files that already exist. Folders are always merged. */
    public enum Conflict { SKIP, REPLACE }

    /**
     * @param file    file being transferred, or an empty string
     * @param total   bytes known when the transfer started; files can change in the meantime
     * @param skipped files left out because they exist, or because they are links or special files
     * @param message problem to show, or an empty string
     */
    public record Progress(State state, String file, long bytes, long total, int files, int skipped,
                           String message) {

        public boolean finished() {
            return state != State.WAITING && state != State.RUNNING;
        }
    }

    private final Direction direction;
    private final String name;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private volatile Progress progress = new Progress(State.WAITING, "", 0, 0, 0, 0, "");

    Transfer(Direction direction, String name) {
        this.direction = direction;
        this.name = name;
    }

    public Direction direction() {
        return direction;
    }

    /** Short description, for example the name of the only file. */
    public String name() {
        return name;
    }

    public Progress progress() {
        return progress;
    }

    boolean isCancelled() {
        return cancelled.get();
    }

    /** Returns whether this call was the one that cancelled it. */
    boolean markCancelled() {
        return cancelled.compareAndSet(false, true);
    }

    void started(long total) {
        progress = new Progress(State.RUNNING, "", 0, total, 0, 0, "");
    }

    void fileStarted(String file) {
        var now = progress;
        progress = new Progress(now.state, file, now.bytes, now.total, now.files, now.skipped, "");
    }

    void advanced(long bytes) {
        var now = progress;
        progress = new Progress(now.state, now.file, now.bytes + bytes, now.total, now.files, now.skipped, "");
    }

    void fileDone() {
        var now = progress;
        progress = new Progress(now.state, now.file, now.bytes, now.total, now.files + 1, now.skipped, "");
    }

    void skipped() {
        var now = progress;
        progress = new Progress(now.state, now.file, now.bytes, now.total, now.files, now.skipped + 1, "");
    }

    void finished(State state, String message) {
        var now = progress;
        progress = new Progress(state, "", now.bytes, now.total, now.files, now.skipped, message);
    }
}
