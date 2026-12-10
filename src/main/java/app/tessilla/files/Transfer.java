package app.tessilla.files;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

import static app.tessilla.i18n.Texts.tr;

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
     * One of the files being transferred.
     *
     * @param id    different for each file of a transfer, because files can have the same name
     * @param bytes part already transferred, also by earlier attempts
     * @param total size when the file started, which can change in the meantime
     */
    public record ActiveFile(long id, String name, long bytes, long total) {
    }

    /** Counts what is transferred of one file. */
    final class FileProgress {

        private final long id;
        private final String name;
        private final long total;
        private long bytes;

        private FileProgress(long id, String name, long total) {
            this.id = id;
            this.name = name;
            this.total = total;
        }

        void advanced(long count) {
            synchronized (Transfer.this) {
                bytes += count;
                update(progress.file, count, 0, 0, 0);
            }
        }

        /** Counts what an earlier attempt had transferred. */
        void reused(long count) {
            synchronized (Transfer.this) {
                bytes += count;
                update(progress.file, count, count, 0, 0);
            }
        }

        /** Must always be called, whatever happened to the file. */
        void end() {
            synchronized (Transfer.this) {
                active.remove(this);
            }
        }
    }

    /**
     * @param file    the last file that started, or an empty string
     * @param active  all the files being transferred now
     * @param total   bytes known when the transfer started; files can change in the meantime
     * @param reused  part of {@code bytes} that an earlier attempt had already transferred
     * @param skipped files left out because they exist, have changed, or are links or special files
     * @param message problem to show, or an empty string
     * @param elapsed time taken by this attempt and the earlier ones, with the preparation, but without
     *                the pauses and the time spent waiting for other transfers
     */
    public record Progress(State state, String file, List<ActiveFile> active, long bytes, long total, long reused,
                           int files, int skipped, String message, Duration elapsed) {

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
    private final List<FileProgress> active = new ArrayList<>();
    private long lastId;
    /** Without the active files, and before the end without the time: they are added when someone asks. */
    private Progress progress = new Progress(State.WAITING, "", List.of(), 0, 0, 0, 0, 0, "", Duration.ZERO);
    /** When this attempt started, or empty if it did not. */
    private OptionalLong start = OptionalLong.empty();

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
        var now = progress;
        if (now.finished()) {
            return now;
        }
        var files = active.stream()
                .map(one -> new ActiveFile(one.id, one.name, one.bytes, one.total)).toList();
        return new Progress(now.state, now.file, files, now.bytes, now.total, now.reused, now.files, now.skipped,
                now.message, job.elapsed().plus(attempt()));
    }

    /** Time since this attempt started. */
    private Duration attempt() {
        return start.isEmpty() ? Duration.ZERO : Duration.ofNanos(System.nanoTime() - start.getAsLong());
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
            throw new FilesException(tr("transfer.interrupted"));
        }
    }

    synchronized void started(long total) {
        if (start.isEmpty()) {
            // The second call only gives the total, after the preparation.
            start = OptionalLong.of(System.nanoTime());
        }
        progress = new Progress(State.RUNNING, "", List.of(), 0, total, 0, 0, 0, "", Duration.ZERO);
    }

    synchronized FileProgress fileStarted(String file, long size) {
        var started = new FileProgress(++lastId, file, size);
        active.add(started);
        update(file, 0, 0, 0, 0);
        return started;
    }

    /** Counts a whole file that an earlier attempt had transferred. */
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
        progress = new Progress(now.state, file, List.of(), now.bytes + bytes, now.total, now.reused + reused,
                now.files + files, now.skipped + skipped, "", Duration.ZERO);
    }

    synchronized void finished(State state, String message) {
        var now = progress;
        // Only once, or the attempt would count twice for the next one.
        job.addElapsed(attempt());
        start = OptionalLong.empty();
        progress = new Progress(state, "", List.of(), now.bytes, now.total, now.reused, now.files, now.skipped,
                message, job.elapsed());
    }
}
