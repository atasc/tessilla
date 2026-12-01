package app.tessera.files;

import java.util.ArrayList;
import java.util.List;

/** One attempt at an upload or a download, possibly of several files. Can be used from any thread. */
public final class Transfer {

    public enum Direction { UPLOAD, DOWNLOAD }

    /** After PAUSED and FAILED, the transfer can be resumed. */
    public enum State { WAITING, RUNNING, PAUSED, DONE, FAILED, CANCELLED }

    /** What to do with files that already exist. Folders are always merged. */
    public enum Conflict { SKIP, REPLACE }

    /** What the user asked for. A pause keeps incomplete files, and a cancellation removes them. */
    enum Stop { NONE, PAUSE, CANCEL }

    /**
     * @param file    the last file that started, or an empty string
     * @param active  all the files being transferred now
     * @param total   bytes known when the transfer started; files can change in the meantime
     * @param reused  part of {@code bytes} that an earlier attempt had already transferred
     * @param skipped files left out because they exist, have changed, or are links or special files
     * @param message problem to show, or an empty string
     */
    public record Progress(State state, String file, List<String> active, long bytes, long total, long reused,
                           int files, int skipped, String message) {

        public boolean finished() {
            return state != State.WAITING && state != State.RUNNING;
        }

        public boolean canResume() {
            return state == State.PAUSED || state == State.FAILED;
        }
    }

    private final TransferJob job;
    private Stop stop = Stop.NONE;
    /** Set when one of the files fails, so that those copied at the same time stop too. */
    private boolean broken;
    private final List<String> active = new ArrayList<>();
    private Progress progress = new Progress(State.WAITING, "", List.of(), 0, 0, 0, 0, 0, "");

    Transfer(TransferJob job) {
        this.job = job;
    }

    TransferJob job() {
        return job;
    }

    public Direction direction() {
        return job.direction();
    }

    /** Short description, for example the name of the only file. */
    public String name() {
        return job.name();
    }

    public synchronized Progress progress() {
        return progress;
    }

    synchronized Stop stop() {
        return stop;
    }

    /** Returns whether this changed anything. A cancellation wins over a pause. */
    synchronized boolean requestStop(Stop requested) {
        if (progress.finished() || requested.compareTo(stop) <= 0) {
            return false;
        }
        stop = requested;
        return true;
    }

    synchronized void breakOff() {
        broken = true;
    }

    /** Whether it was asked to stop, or has to stop because one of its files failed. */
    synchronized boolean isStopping() {
        return stop != Stop.NONE || broken;
    }

    synchronized void checkRunning() throws FilesException {
        if (isStopping()) {
            throw new FilesException("Trasferimento interrotto");
        }
    }

    synchronized void started(long total) {
        progress = new Progress(State.RUNNING, "", List.of(), 0, total, 0, 0, 0, "");
    }

    synchronized void fileStarted(String file) {
        active.add(file);
        update(file, 0, 0, 0, 0);
    }

    /** Must follow each {@link #fileStarted}, whatever happened to the file. */
    synchronized void fileEnded(String file) {
        // Files in different folders can have the same name.
        active.remove(file);
        if (!progress.finished()) {
            update(progress.file, 0, 0, 0, 0);
        }
    }

    synchronized void advanced(long bytes) {
        update(progress.file, bytes, 0, 0, 0);
    }

    synchronized void reused(long bytes) {
        update(progress.file, bytes, bytes, 0, 0);
    }

    synchronized void fileDone() {
        update(progress.file, 0, 0, 1, 0);
    }

    synchronized void skipped() {
        update(progress.file, 0, 0, 0, 1);
    }

    private void update(String file, long bytes, long reused, int files, int skipped) {
        var now = progress;
        progress = new Progress(now.state, file, List.copyOf(active), now.bytes + bytes, now.total, now.reused + reused,
                now.files + files, now.skipped + skipped, "");
    }

    synchronized void finished(State state, String message) {
        var now = progress;
        progress = new Progress(state, "", List.of(), now.bytes, now.total, now.reused, now.files, now.skipped, message);
    }
}
