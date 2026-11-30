package app.tessera.files;

import app.tessera.files.Transfer.Conflict;
import app.tessera.files.Transfer.Direction;
import app.tessera.files.Transfer.State;
import app.tessera.files.Transfer.Stop;
import app.tessera.files.TransferJob.Download;
import app.tessera.files.TransferJob.Plan;
import app.tessera.files.TransferJob.Step;
import app.tessera.files.TransferJob.Upload;
import org.apache.sshd.sftp.common.SftpException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs transfers, in order. Up to {@link #MAX_CHANNELS} files are transferred at the same time, of
 * one transfer or of several. A large transfer gives up its extra channels when another one waits.
 *
 * <p>Stopping a transfer closes its channels only, which also works when the server does not
 * answer, and leaves the terminal alone.
 */
public final class TransferQueue implements AutoCloseable {

    /** Servers usually allow ten channels for each connection, and terminals use them too. */
    static final int MAX_CHANNELS = 3;

    private static final Logger LOG = LoggerFactory.getLogger(TransferQueue.class);
    private static final int MAX_FILES = 100_000;
    /** With less to do, opening more channels would take longer than it saves. */
    private static final int MANY_FILES = 10;
    private static final long MANY_BYTES = 4 * 1024 * 1024;
    private static final long CHANNEL_WAIT_MILLIS = 200;

    private final FileSource source;
    private final PartialFiles partials;
    private final FileCopier copier;
    private final ExecutorService executor =
            Executors.newFixedThreadPool(MAX_CHANNELS, Thread.ofVirtual().name("transfers-", 0).factory());
    private final Semaphore channels = new Semaphore(MAX_CHANNELS, true);
    private final List<Transfer> pending = new ArrayList<>();
    /** The channels of the transfers that have started. */
    private final Map<Transfer, Set<RemoteFiles>> open = new HashMap<>();

    public TransferQueue(FileSource source, PartialFiles partials) {
        this.source = source;
        this.partials = partials;
        copier = new FileCopier(source, partials);
    }

    /** Uploads files and folders into a remote folder. */
    public Transfer upload(List<Path> sources, String folder, Conflict conflict) {
        var chosen = List.copyOf(sources);
        return submit(new TransferJob(Direction.UPLOAD, describe(chosen.stream()
                .map(path -> path.getFileName().toString()).toList()), conflict,
                (_, transfer) -> planUpload(transfer, chosen, folder), (_, _) -> { }));
    }

    /** Downloads files and folders into a local folder. */
    public Transfer download(List<RemoteFile> sources, Path folder, Conflict conflict) {
        var chosen = List.copyOf(sources);
        return submit(new TransferJob(Direction.DOWNLOAD,
                describe(chosen.stream().map(RemoteFile::name).toList()), conflict,
                (remote, transfer) -> planDownload(remote, transfer, chosen, folder), (_, _) -> { }));
    }

    /** Transfers what the plan says, replacing files, then does the rest only if everything is complete. */
    Transfer run(Direction direction, String name, TransferJob.Planner planner, TransferJob.Finish finish) {
        return submit(new TransferJob(direction, name, Conflict.REPLACE, planner, finish));
    }

    /** Tries again a transfer that was paused or failed, continuing from what is already done. */
    public Transfer resume(Transfer transfer) {
        if (!transfer.progress().canResume()) {
            throw new IllegalArgumentException("This transfer cannot be resumed");
        }
        return submit(transfer.job());
    }

    /** Stops a transfer. Incomplete files are kept, if possible, to resume it. */
    public void pause(Transfer transfer) {
        stop(transfer, Stop.PAUSE);
    }

    /** Cancels a transfer, and removes its incomplete files. Files already complete are kept. */
    public void cancel(Transfer transfer) {
        stop(transfer, Stop.CANCEL);
    }

    /** Removes the incomplete files of a transfer that will not be resumed. Does not wait. */
    public void discard(Transfer transfer) {
        var kept = transfer.job().takePartials();
        if (!kept.isEmpty()) {
            Thread.ofVirtual().name("transfer-discard").start(() -> kept.stream()
                    .filter(partials::reserve).forEach(copier::discard));
        }
    }

    private void stop(Transfer transfer, Stop how) {
        List<RemoteFiles> toClose;
        synchronized (this) {
            if (!transfer.requestStop(how)) {
                return;
            }
            var used = open.get(transfer);
            if (used == null) {
                transfer.finished(stopped(how), "");
                return;
            }
            toClose = List.copyOf(used);
        }
        // Closing can wait for the server, and the caller may be the JavaFX thread.
        toClose.forEach(TransferQueue::closeLater);
    }

    private static State stopped(Stop how) {
        return how == Stop.PAUSE ? State.PAUSED : State.CANCELLED;
    }

    private static void closeLater(RemoteFiles channel) {
        Thread.ofVirtual().name("transfer-stop").start(() -> closeQuietly(channel));
    }

    private static void closeQuietly(RemoteFiles channel) {
        try {
            channel.close();
        } catch (IOException e) {
            LOG.debug("Could not close the channel of a transfer", e);
        }
    }

    /** Whether some transfer has not ended yet. */
    public synchronized boolean isBusy() {
        return pending.stream().anyMatch(transfer -> !transfer.progress().finished());
    }

    /** Cancels everything. Returns at once; incomplete files are removed if the connection is still open. */
    @Override
    public void close() {
        close(Stop.CANCEL);
    }

    /** Like {@link #close}, but keeps incomplete files: the same transfer will continue them. */
    public void closeKeepingFiles() {
        close(Stop.PAUSE);
    }

    private void close(Stop how) {
        List<Transfer> unfinished;
        synchronized (this) {
            unfinished = List.copyOf(pending);
        }
        unfinished.forEach(transfer -> stop(transfer, how));
        executor.shutdown();
    }

    // --- Running ---

    private Transfer submit(TransferJob job) {
        var transfer = new Transfer(job);
        synchronized (this) {
            pending.add(transfer);
        }
        executor.execute(() -> run(transfer));
        return transfer;
    }

    private void run(Transfer transfer) {
        boolean allowed = false;
        FileSource.Hold hold = null;
        try {
            while (!allowed) {
                if (transfer.stop() != Stop.NONE) {
                    return;
                }
                allowed = channels.tryAcquire(CHANNEL_WAIT_MILLIS, TimeUnit.MILLISECONDS);
            }
            // Until the end, because incomplete files are removed after the transfer stops.
            hold = source.hold();
            synchronized (this) {
                if (transfer.stop() != Stop.NONE) {
                    return;
                }
                open.put(transfer, new HashSet<>());
                transfer.started(0);
            }
            try (var main = new Channel(transfer)) {
                var plan = transfer.job().planner().plan(main.files, transfer);
                copyAll(main.files, transfer, plan);
                transfer.checkRunning();
                transfer.job().finish().run(main.files, transfer);
                finish(transfer, State.DONE, "");
            }
        } catch (IOException | RuntimeException e) {
            var stop = transfer.stop();
            if (stop != Stop.NONE) {
                finish(transfer, stopped(stop), leftover(e));
            } else {
                LOG.warn("Transfer failed: {}", e.getClass().getSimpleName());
                finish(transfer, State.FAILED, explain(e));
            }
        } catch (InterruptedException e) {
            finish(transfer, State.CANCELLED, "");
        } finally {
            if (allowed) {
                channels.release();
            }
            synchronized (this) {
                open.remove(transfer);
                pending.remove(transfer);
            }
            if (hold != null) {
                hold.close();
            }
        }
    }

    /** A request to stop that arrives after this is too late: the files are already complete. */
    private synchronized void finish(Transfer transfer, State state, String message) {
        transfer.finished(state, message);
    }

    /** A channel that is closed when its transfer stops. */
    private final class Channel implements AutoCloseable {

        private final Transfer transfer;
        private final RemoteFiles files;

        private Channel(Transfer transfer) throws IOException {
            this.transfer = transfer;
            files = source.open();
            synchronized (TransferQueue.this) {
                open.get(transfer).add(files);
            }
            if (transfer.stop() != Stop.NONE) {
                close();
                transfer.checkRunning();
            }
        }

        /** Never fails: what matters is whether the files are complete. */
        @Override
        public void close() {
            synchronized (TransferQueue.this) {
                open.get(transfer).remove(files);
            }
            closeQuietly(files);
        }
    }

    private void copyAll(RemoteFiles main, Transfer transfer, Plan plan) throws IOException, InterruptedException {
        var job = transfer.job();
        transfer.started(plan.steps().stream().mapToLong(Step::size).sum());
        for (int i = 0; i < plan.ignored(); i++) {
            transfer.skipped();
        }
        // All the folders first, because files are not copied in order.
        for (var step : plan.steps()) {
            transfer.checkRunning();
            if (step.folder() && !job.isDone(step)) {
                copier.prepareFolder(main, step);
                job.markDone(step);
            }
        }
        var files = new ConcurrentLinkedQueue<Step>();
        long bytes = 0;
        for (var step : plan.steps()) {
            if (step.folder()) {
                continue;
            }
            if (job.isDone(step)) {
                transfer.reused(step.size());
                transfer.fileDone();
            } else {
                files.add(step);
                bytes += step.size();
            }
        }
        var problem = new AtomicReference<Exception>();
        var helpers = new ArrayList<Thread>();
        int useful = files.size() >= MANY_FILES || bytes >= MANY_BYTES ? Math.min(files.size(), MAX_CHANNELS) : 1;
        while (helpers.size() < useful - 1 && !channels.hasQueuedThreads() && channels.tryAcquire()) {
            helpers.add(Thread.ofVirtual().name("transfer-helper").start(() -> {
                try {
                    help(transfer, files, problem);
                } finally {
                    channels.release();
                }
            }));
        }
        copy(main, transfer, files, problem, false);
        for (var helper : helpers) {
            helper.join();
        }
        switch (problem.get()) {
            case null -> { }
            case IOException e -> throw e;
            case RuntimeException e -> throw e;
            case Exception e -> throw new IllegalStateException(e);
        }
    }

    /** Copies files on one more channel. If the server refuses it, the others do all the work. */
    private void help(Transfer transfer, Queue<Step> files, AtomicReference<Exception> problem) {
        Channel channel;
        try {
            channel = new Channel(transfer);
        } catch (IOException | RuntimeException e) {
            LOG.debug("No more channels for this transfer", e);
            return;
        }
        try (channel) {
            copy(channel.files, transfer, files, problem, true);
        }
    }

    /** Records the first problem, which also stops the other channels. */
    private void copy(RemoteFiles remote, Transfer transfer, Queue<Step> files, AtomicReference<Exception> problem,
                      boolean extra) {
        try {
            for (var step = files.poll(); step != null; step = files.poll()) {
                transfer.checkRunning();
                copier.copy(remote, transfer, step);
                if (extra && channels.hasQueuedThreads()) {
                    return;
                }
            }
        } catch (IOException | RuntimeException e) {
            if (!problem.compareAndSet(null, e)) {
                // Keeps what it says about files left on the server.
                for (var suppressed : e.getSuppressed()) {
                    problem.get().addSuppressed(suppressed);
                }
            }
            transfer.breakOff();
        }
    }

    // --- Planning ---

    private static Plan planUpload(Transfer transfer, List<Path> sources, String folder) throws IOException {
        var steps = new ArrayList<Step>();
        int[] ignored = new int[1];
        for (var chosen : sources) {
            // The user chose these, so a link means the file it points to.
            var name = RemoteFile.checkName(chosen.getFileName().toString());
            plan(steps, chosen.toRealPath(), RemoteFiles.join(folder, name), transfer, ignored, 0);
        }
        return new Plan(steps, ignored[0]);
    }

    private static void plan(List<Step> steps, Path file, String target, Transfer transfer, int[] ignored, int depth)
            throws IOException {
        transfer.checkRunning();
        RemoteFiles.checkDepth(depth);
        checkCount(steps.size());
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            steps.add(new Upload(file, target, false, Files.size(file), Expected.ANYTHING));
        } else if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
            steps.add(new Upload(file, target, true, 0, Expected.ANYTHING));
            List<Path> children;
            try (var stream = Files.list(file)) {
                children = stream.sorted().toList();
            }
            for (var child : children) {
                plan(steps, child, RemoteFiles.join(target, child.getFileName().toString()),
                        transfer, ignored, depth + 1);
            }
        } else {
            ignored[0]++;
        }
    }

    private static Plan planDownload(RemoteFiles remote, Transfer transfer, List<RemoteFile> sources, Path folder)
            throws IOException {
        var steps = new ArrayList<Step>();
        int[] ignored = new int[1];
        for (var chosen : sources) {
            if (chosen.regular() || chosen.folder()) {
                plan(steps, remote, chosen, folder, transfer, ignored, 0);
            } else {
                ignored[0]++;
            }
        }
        return new Plan(steps, ignored[0]);
    }

    private static void plan(List<Step> steps, RemoteFiles remote, RemoteFile file, Path folder,
                             Transfer transfer, int[] ignored, int depth) throws IOException {
        transfer.checkRunning();
        RemoteFiles.checkDepth(depth);
        checkCount(steps.size());
        var target = child(folder, file.name());
        steps.add(new Download(file, target, file.folder(), Expected.ANYTHING));
        if (!file.folder()) {
            return;
        }
        for (var inner : remote.list(file.path())) {
            // Links inside folders could lead anywhere, or form a loop.
            if (inner.link() || !inner.regular() && !inner.folder()) {
                ignored[0]++;
            } else {
                plan(steps, remote, inner, target, transfer, ignored, depth + 1);
            }
        }
    }

    /** Adds a name to a folder, and checks again that the result is directly inside it. */
    static Path child(Path folder, String name) throws FilesException {
        var target = folder.resolve(RemoteFile.checkName(name));
        if (!folder.equals(target.getParent()) || !target.normalize().equals(folder.normalize().resolve(name))) {
            throw new FilesException("Nome non valido: " + RemoteFile.visible(name));
        }
        return target;
    }

    static void checkCount(int count) throws FilesException {
        if (count >= MAX_FILES) {
            throw new FilesException("Ci sono troppi file: il massimo è " + MAX_FILES + " per trasferimento");
        }
    }

    private static String describe(List<String> names) {
        return names.size() == 1 ? RemoteFile.visible(names.getFirst()) : names.size() + " elementi";
    }

    private static String explain(Exception error) {
        var text = switch (error) {
            case FilesException known -> known.getMessage();
            case SftpException server -> SftpFiles.explain("file", server).getMessage();
            case AccessDeniedException _, NoSuchFileException _, FileAlreadyExistsException _ ->
                    LocalFiles.explain((IOException) error);
            case IllegalArgumentException invalid -> invalid.getMessage();
            default -> "Trasferimento interrotto: " + error.getMessage();
        };
        var leftover = leftover(error);
        return leftover.isEmpty() ? text : text + ". " + leftover;
    }

    private static String leftover(Exception error) {
        for (var suppressed : error.getSuppressed()) {
            if (suppressed instanceof FilesException known) {
                return known.getMessage();
            }
        }
        return "";
    }
}
