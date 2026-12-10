package app.tessilla.files;

import app.tessilla.files.OperationLog.Outcome;
import app.tessilla.files.Transfer.Conflict;
import app.tessilla.files.Transfer.Direction;
import app.tessilla.files.Transfer.State;
import app.tessilla.files.Transfer.Stop;
import app.tessilla.files.TransferJob.Download;
import app.tessilla.files.TransferJob.Plan;
import app.tessilla.files.TransferJob.Step;
import app.tessilla.files.TransferJob.Upload;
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
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static app.tessilla.i18n.Texts.tr;

/**
 * Runs transfers, in order. Up to a limit, files are transferred at the same time, of one
 * transfer or of several. Each file needs many answers from the server, so with a distant one the speed
 * depends on how many files are copied together. A transfer gives up its extra channels when another one waits, and
 * takes them again when they are free.
 *
 * <p>Stopping a transfer closes its channels only, which also works when the server does not
 * answer, and leaves the terminal alone.
 */
public final class TransferQueue implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(TransferQueue.class);
    private static final int MAX_FILES = 100_000;
    private static final long CHANNEL_WAIT_MILLIS = 200;

    private final FileSource source;
    private final PartialFiles partials;
    private final FileCopier copier;
    private final OperationLog log;
    /** As many threads as the limit, so waiting transfers start in order. */
    private final ThreadPoolExecutor executor;
    private final Places places;
    private final Set<Crew> crews = ConcurrentHashMap.newKeySet();
    private int limit;
    private final List<Transfer> pending = new ArrayList<>();
    /** The channels of the transfers that have started. */
    private final Map<Transfer, Set<RemoteFiles>> open = new HashMap<>();

    /** The places for files that are transferred at the same time, whose number can change. */
    private static final class Places {

        private final Semaphore free;
        /** Places in use that must not be used again, because the limit was lowered. */
        private int surplus;
        /** Helpers that are leaving because of the surplus, and still have their places. */
        private int leaving;

        private Places(int count) {
            free = new Semaphore(count, true);
        }

        private boolean tryTake() {
            return free.tryAcquire();
        }

        private boolean tryTake(long millis) throws InterruptedException {
            return free.tryAcquire(millis, TimeUnit.MILLISECONDS);
        }

        private boolean areWanted() {
            return free.hasQueuedThreads();
        }

        private boolean areFree() {
            return free.availablePermits() > 0;
        }

        /**
         * Gives back a place, only after its channel is closed.
         *
         * @param left whether {@link #leaveIfSurplus} asked for it
         */
        private synchronized void giveBack(boolean left) {
            if (left) {
                leaving--;
            }
            if (surplus > 0) {
                surplus--;
            } else {
                free.release();
            }
        }

        /**
         * Returns whether a helper must leave, because there are too many. Until it gives back its place,
         * its channel still counts. Only as many as necessary leave, even if their files end together.
         */
        private synchronized boolean leaveIfSurplus() {
            if (surplus <= leaving) {
                return false;
            }
            leaving++;
            return true;
        }

        private synchronized void add(int count) {
            int kept = Math.min(count, surplus);
            surplus -= kept;
            free.release(count - kept);
        }

        /** Never waits for the places in use. */
        private synchronized void remove(int count) {
            int left = count;
            while (left > 0 && free.tryAcquire()) {
                left--;
            }
            surplus += left;
        }
    }

    /** A queue whose operations are not shown. */
    public TransferQueue(FileSource source, PartialFiles partials, int limit) {
        this(source, partials, limit, new OperationLog());
    }

    /** @param limit see {@link #setLimit} */
    public TransferQueue(FileSource source, PartialFiles partials, int limit, OperationLog log) {
        this.limit = limit;
        places = new Places(limit);
        executor = new ThreadPoolExecutor(limit, limit, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                Thread.ofVirtual().name("transfers-", 0).factory());
        this.log = log;
        this.source = source;
        this.partials = partials;
        copier = new FileCopier(source, partials);
    }

    OperationLog log() {
        return log;
    }

    /**
     * Changes how many files are transferred at the same time, also now. With a lower limit, the files
     * that have already started go on, but fewer follow them. Does not wait.
     */
    public synchronized void setLimit(int newLimit) {
        int more = newLimit - limit;
        limit = newLimit;
        if (more > 0) {
            // The greatest size can never be less than the usual one.
            executor.setMaximumPoolSize(newLimit);
            executor.setCorePoolSize(newLimit);
            places.add(more);
            // Otherwise they would only notice with their next file, which can take long.
            crews.forEach(Crew::recruit);
        } else if (more < 0) {
            places.remove(-more);
            executor.setCorePoolSize(newLimit);
            executor.setMaximumPoolSize(newLimit);
        }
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
                log.start(describe(transfer), transfer.name())
                        .end(Outcome.STOPPED, tr("transferQueue.notStarted"));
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
        OperationLog.Operation operation = null;
        try {
            while (!allowed) {
                if (transfer.stop() != Stop.NONE) {
                    return;
                }
                allowed = places.tryTake(CHANNEL_WAIT_MILLIS);
            }
            // Until the end, because incomplete files are removed after the transfer stops.
            hold = source.hold();
            synchronized (this) {
                if (transfer.stop() != Stop.NONE) {
                    return;
                }
                open.put(transfer, new HashSet<>());
                transfer.started(0);
                operation = log.start(describe(transfer), transfer.name());
            }
            try (var main = openMain(transfer)) {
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
                places.giveBack(false);
            }
            synchronized (this) {
                open.remove(transfer);
                pending.remove(transfer);
            }
            if (operation != null) {
                end(operation, transfer.progress());
            }
            if (hold != null) {
                hold.close();
            }
        }
    }

    private static void end(OperationLog.Operation operation, Transfer.Progress progress) {
        var outcome = switch (progress.state()) {
            case DONE -> Outcome.DONE;
            case PAUSED, CANCELLED -> Outcome.STOPPED;
            case FAILED, WAITING, RUNNING -> Outcome.FAILED;
        };
        var counts = progress.skipped() == 0 ? tr("transferQueue.completed", progress.files())
                : tr("transferQueue.completedAndSkipped", progress.files(), progress.skipped());
        operation.end(outcome, progress.message().isEmpty() ? counts : progress.message() + " (" + counts + ")");
    }

    private static String describe(Transfer transfer) {
        return transfer.direction() == Direction.UPLOAD ? tr("transferQueue.upload")
                : tr("transferQueue.download");
    }

    /** A request to stop that arrives after this is too late: the files are already complete. */
    private synchronized void finish(Transfer transfer, State state, String message) {
        transfer.finished(state, message);
    }

    /**
     * Opens the first channel. While other transfers have some, a refusal can mean that the server
     * allows no more of them, so it tries again until they end.
     */
    private Channel openMain(Transfer transfer) throws IOException, InterruptedException {
        while (true) {
            // Asked before: after a refusal, the others may have just ended, and left a channel free.
            boolean others = othersAreOpen(transfer);
            try {
                return new Channel(transfer);
            } catch (IOException e) {
                if (transfer.isStopping() || !others) {
                    throw e;
                }
                LOG.debug("No channel for this transfer yet", e);
            }
            Thread.sleep(CHANNEL_WAIT_MILLIS);
        }
    }

    private synchronized boolean othersAreOpen(Transfer transfer) {
        return open.entrySet().stream().anyMatch(entry -> entry.getKey() != transfer && !entry.getValue().isEmpty());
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
                log.run(tr("transferQueue.prepareFolder"), step.place(), () -> copier.prepareFolder(main, step));
                job.markDone(step);
            }
        }
        var files = new ConcurrentLinkedQueue<Step>();
        for (var step : plan.steps()) {
            if (step.folder()) {
                continue;
            }
            if (job.isDone(step)) {
                transfer.reused(step.size());
                transfer.fileDone();
            } else {
                files.add(step);
            }
        }
        var crew = new Crew(transfer, files);
        crews.add(crew);
        try {
            crew.copyAll(main);
        } finally {
            crews.remove(crew);
        }
    }

    /** The channels that copy the files of one transfer together. */
    private final class Crew {

        private final Transfer transfer;
        private final Queue<Step> files;
        private final AtomicReference<Exception> problem = new AtomicReference<>();
        /** A helper can add another one, always before it ends. */
        private final Queue<Thread> helpers = new ConcurrentLinkedQueue<>();
        /** Helpers that have not taken a file yet. */
        private final AtomicInteger starting = new AtomicInteger();
        /** Whether the server refused a channel. Asking again for each file would waste time. */
        private volatile boolean refused;
        /** Set when there are no helpers left to wait for. After that, none can be added. */
        private boolean ended;

        private Crew(Transfer transfer, Queue<Step> files) {
            this.transfer = transfer;
            this.files = files;
        }

        private void copyAll(RemoteFiles main) throws IOException, InterruptedException {
            copy(main, false);
            for (var helper = nextHelper(); helper != null; helper = nextHelper()) {
                helper.join();
            }
            switch (problem.get()) {
                case null -> { }
                case IOException e -> throw e;
                case RuntimeException e -> throw e;
                case Exception e -> throw new IllegalStateException(e);
            }
        }

        private synchronized Thread nextHelper() {
            var helper = helpers.poll();
            ended = helper == null;
            return helper;
        }

        /** Uses the free channels, if there are files for them. Others can free some at any time. */
        private synchronized void recruit() {
            while (!ended && !refused && !transfer.isStopping() && !places.areWanted() && places.areFree()
                    && files.size() > starting.get() && places.tryTake()) {
                starting.incrementAndGet();
                helpers.add(Thread.ofVirtual().name("transfer-helper").start(this::help));
            }
        }

        /**
         * Copies files on one more channel, then gives back its place. If the server refuses the channel,
         * the others do all the work.
         */
        private void help() {
            boolean left = false;
            try {
                Channel channel;
                try {
                    channel = new Channel(transfer);
                } catch (IOException | RuntimeException e) {
                    LOG.debug("No more channels for this transfer", e);
                    refused = true;
                    return;
                } finally {
                    starting.decrementAndGet();
                }
                try (channel) {
                    left = copy(channel.files, true);
                }
            } finally {
                places.giveBack(left);
                if (left) {
                    // The limit may have been raised meanwhile, when this place was not free yet.
                    crews.forEach(Crew::recruit);
                }
            }
        }

        private void copyFile(RemoteFiles remote, Step step) throws IOException {
            var operation = switch (step) {
                case Upload(var from, var to, _, _, _) ->
                        log.start(tr("transferQueue.uploadFile"), from + " → " + to);
                case Download(var from, var to, _, _) ->
                        log.start(tr("transferQueue.downloadFile"), from.path() + " → " + to);
            };
            var outcome = Outcome.FAILED;
            var detail = tr("transferQueue.internalError");
            try {
                boolean copied = copier.copy(remote, transfer, step);
                outcome = copied ? Outcome.DONE : Outcome.SKIPPED;
                detail = copied ? "" : tr("transferQueue.skipped");
            } catch (IOException | RuntimeException e) {
                // Stopping closes the channels, and then every file that was being copied fails.
                boolean stopped = transfer.isStopping();
                outcome = stopped ? Outcome.STOPPED : Outcome.FAILED;
                detail = stopped ? leftover(e) : explain(e);
                throw e;
            } finally {
                operation.end(outcome, detail);
            }
        }

        /**
         * Records the first problem, which also stops the other channels. Returns whether it ended because
         * of {@link Places#leaveIfSurplus}.
         */
        private boolean copy(RemoteFiles remote, boolean extra) {
            try {
                for (var step = files.poll(); step != null; step = files.poll()) {
                    transfer.checkRunning();
                    recruit();
                    copyFile(remote, step);
                    if (extra && places.leaveIfSurplus()) {
                        return true;
                    }
                    if (extra && places.areWanted()) {
                        return false;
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
            return false;
        }
    }

    // --- Planning ---

    private static Plan planUpload(Transfer transfer, List<Path> sources, String folder) throws IOException {
        var steps = new ArrayList<Step>();
        var starts = new ArrayList<Integer>();
        int[] ignored = new int[1];
        for (var chosen : sources) {
            starts.add(steps.size());
            // The user chose these, so a link means the file it points to.
            var name = RemoteFile.checkName(chosen.getFileName().toString());
            plan(steps, chosen.toRealPath(), RemoteFiles.join(folder, name), transfer, ignored, 0);
        }
        return new Plan(inTurn(steps, starts), ignored[0]);
    }

    /**
     * Takes one step at a time from each chosen file or folder, so that all of them go on together. The
     * steps of each one stay in order.
     *
     * @param starts where the steps of each one start
     */
    private static List<Step> inTurn(List<Step> steps, List<Integer> starts) {
        var parts = new ArrayList<Iterator<Step>>();
        for (int i = 0; i < starts.size(); i++) {
            parts.add(steps.subList(starts.get(i), i + 1 < starts.size() ? starts.get(i + 1) : steps.size())
                    .iterator());
        }
        var result = new ArrayList<Step>(steps.size());
        while (!parts.isEmpty()) {
            parts.removeIf(part -> !part.hasNext());
            parts.forEach(part -> result.add(part.next()));
        }
        return result;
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
        var starts = new ArrayList<Integer>();
        int[] ignored = new int[1];
        for (var chosen : sources) {
            starts.add(steps.size());
            if (chosen.regular() || chosen.folder()) {
                plan(steps, remote, chosen, folder, transfer, ignored, 0);
            } else {
                ignored[0]++;
            }
        }
        return new Plan(inTurn(steps, starts), ignored[0]);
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
            throw new FilesException(tr("transferQueue.invalidName", RemoteFile.visible(name)));
        }
        return target;
    }

    static void checkCount(int count) throws FilesException {
        if (count >= MAX_FILES) {
            throw new FilesException(tr("transferQueue.tooMany", MAX_FILES));
        }
    }

    /** The name of a transfer of these files. */
    public static String describe(List<String> names) {
        return names.size() == 1 ? RemoteFile.visible(names.getFirst())
                : tr("transferQueue.items", names.size());
    }

    private static String explain(Exception error) {
        var text = switch (error) {
            case FilesException known -> known.getMessage();
            case SftpException server -> SftpFiles.explain("file", server).getMessage();
            case AccessDeniedException _, NoSuchFileException _, FileAlreadyExistsException _ ->
                    LocalFiles.explain((IOException) error);
            case IllegalArgumentException invalid -> invalid.getMessage();
            default -> tr("transferQueue.interrupted", error.getMessage());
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
