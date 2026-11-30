package app.tessera.files;

import app.tessera.files.Transfer.Conflict;
import app.tessera.files.Transfer.Direction;
import app.tessera.files.Transfer.State;
import org.apache.sshd.sftp.common.SftpException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs transfers one at a time. Each file is written with a temporary name and takes its real name
 * only when it is complete, so an interruption never damages an existing file.
 *
 * <p>Each transfer has its own channel. Cancelling closes that channel only, which also works when
 * the server does not answer, and leaves the terminal alone.
 */
public final class TransferQueue implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(TransferQueue.class);
    private static final int BUFFER_BYTES = 64 * 1024;
    private static final int MAX_FILES = 100_000;

    private interface Work {
        void run(RemoteFiles remote, Transfer transfer) throws IOException;
    }

    /** A step of a transfer. Parents always come before their contents. */
    private record Upload(Path source, String target, boolean folder) {
    }

    private record Download(RemoteFile source, Path target) {
    }

    private final FileSource source;
    private final ExecutorService executor =
            Executors.newSingleThreadExecutor(Thread.ofVirtual().name("transfers").factory());
    private final List<Transfer> pending = new ArrayList<>();

    private Transfer running;
    private RemoteFiles channel;

    public TransferQueue(FileSource source) {
        this.source = source;
    }

    /** Uploads files and folders into a remote folder. */
    public Transfer upload(List<Path> sources, String folder, Conflict conflict) {
        var chosen = List.copyOf(sources);
        return submit(new Transfer(Direction.UPLOAD, describe(chosen.stream()
                .map(path -> path.getFileName().toString()).toList())),
                (remote, transfer) -> upload(remote, transfer, chosen, folder, conflict));
    }

    /** Downloads files and folders into a local folder. */
    public Transfer download(List<RemoteFile> sources, Path folder, Conflict conflict) {
        var chosen = List.copyOf(sources);
        return submit(new Transfer(Direction.DOWNLOAD, describe(chosen.stream().map(RemoteFile::name).toList())),
                (remote, transfer) -> download(remote, transfer, chosen, folder, conflict));
    }

    /** Cancels a transfer. Files already complete are kept. */
    public void cancel(Transfer transfer) {
        RemoteFiles open = null;
        synchronized (this) {
            if (transfer.progress().finished() || !transfer.markCancelled()) {
                return;
            }
            if (transfer == running) {
                open = channel;
            } else {
                transfer.finished(State.CANCELLED, "");
            }
        }
        if (open != null) {
            // Closing can wait for the server, and the caller may be the JavaFX thread.
            closeLater(open);
        }
    }

    private static void closeLater(RemoteFiles channel) {
        Thread.ofVirtual().name("transfer-cancel").start(() -> {
            try {
                channel.close();
            } catch (IOException e) {
                LOG.debug("Could not close the channel of a cancelled transfer", e);
            }
        });
    }

    /** Whether some transfer has not ended yet. */
    public synchronized boolean isBusy() {
        return pending.stream().anyMatch(transfer -> !transfer.progress().finished());
    }

    /** Cancels everything. Returns at once; the temporary files are removed if the connection is still open. */
    @Override
    public void close() {
        List<Transfer> open;
        synchronized (this) {
            open = List.copyOf(pending);
        }
        open.forEach(this::cancel);
        executor.shutdown();
    }

    private Transfer submit(Transfer transfer, Work work) {
        synchronized (this) {
            pending.add(transfer);
        }
        executor.execute(() -> run(transfer, work));
        return transfer;
    }

    private void run(Transfer transfer, Work work) {
        try {
            synchronized (this) {
                if (transfer.isCancelled()) {
                    return;
                }
                running = transfer;
                transfer.started(0);
            }
            try (var remote = source.open()) {
                synchronized (this) {
                    channel = remote;
                }
                checkCancelled(transfer);
                work.run(remote, transfer);
                finish(transfer, State.DONE, "");
            }
        } catch (IOException | RuntimeException e) {
            if (transfer.progress().state() == State.DONE) {
                // Only closing the channel failed, after all the files were complete.
                LOG.debug("Could not close the channel of a transfer", e);
            } else if (transfer.isCancelled()) {
                finish(transfer, State.CANCELLED, leftover(e));
            } else {
                LOG.warn("Transfer failed: {}", e.getClass().getSimpleName());
                finish(transfer, State.FAILED, explain(e));
            }
        } finally {
            synchronized (this) {
                running = null;
                channel = null;
                pending.remove(transfer);
            }
        }
    }

    /** A cancellation that arrives now is too late: the files are already complete. */
    private synchronized void finish(Transfer transfer, State state, String message) {
        transfer.finished(state, message);
    }

    // --- Uploads ---

    private void upload(RemoteFiles remote, Transfer transfer, List<Path> sources, String folder, Conflict conflict)
            throws IOException {
        var steps = new ArrayList<Upload>();
        int[] ignored = new int[1];
        for (var chosen : sources) {
            // The user chose these, so a link means the file it points to.
            var name = RemoteFile.checkName(chosen.getFileName().toString());
            plan(steps, chosen.toRealPath(), RemoteFiles.join(folder, name), transfer, ignored, 0);
        }
        long total = 0;
        for (var step : steps) {
            total += step.folder() ? 0 : Files.size(step.source());
        }
        transfer.started(total);
        for (int i = 0; i < ignored[0]; i++) {
            transfer.skipped();
        }
        for (var step : steps) {
            checkCancelled(transfer);
            if (step.folder()) {
                prepareFolder(remote, step.target());
            } else {
                uploadFile(remote, transfer, step, conflict);
            }
        }
    }

    private static void plan(List<Upload> steps, Path file, String target, Transfer transfer, int[] ignored, int depth)
            throws IOException {
        checkCancelled(transfer);
        RemoteFiles.checkDepth(depth);
        checkCount(steps.size());
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            steps.add(new Upload(file, target, false));
        } else if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
            steps.add(new Upload(file, target, true));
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

    private static void prepareFolder(RemoteFiles remote, String path) throws IOException {
        var existing = remote.find(path);
        if (existing.isEmpty()) {
            remote.makeFolder(path);
        } else if (!existing.get().folder()) {
            throw new FilesException("Esiste già un file con il nome della cartella: " + RemoteFile.visible(path));
        }
    }

    private void uploadFile(RemoteFiles remote, Transfer transfer, Upload step, Conflict conflict)
            throws IOException {
        transfer.fileStarted(step.source().getFileName().toString());
        var existing = remote.find(step.target());
        if (existing.isPresent() && conflict == Conflict.SKIP) {
            transfer.skipped();
            return;
        }
        var target = step.target();
        int permissions = localPermissions(step.source());
        if (existing.isPresent()) {
            if (!existing.get().regular()) {
                throw new FilesException("Non è un file e non si può sostituire: " + RemoteFile.visible(target));
            }
            if (!remote.canReplace()) {
                throw new FilesException("Il server non può sostituire i file in modo sicuro: "
                        + RemoteFile.visible(target) + " non è stato modificato");
            }
            // Replace the file a link points to, not the link, and keep its permissions.
            target = existing.get().link() ? remote.resolve(target) : target;
            permissions = existing.get().permissions();
        }
        var temporary = RemoteFiles.join(RemoteFiles.parentOf(target), temporaryName());
        boolean created = false;
        try {
            try (var input = Files.newInputStream(step.source());
                 var output = remote.create(temporary)) {
                created = true;
                copy(input, output, transfer);
            }
            remote.setPermissions(temporary, permissions);
            checkCancelled(transfer);
            if (existing.isPresent()) {
                remote.publishOver(temporary, target);
            } else {
                remote.publish(temporary, target);
            }
        } catch (IOException | RuntimeException e) {
            // Even if the creation seemed to fail, the server may have created the file.
            removeRemote(temporary, created, e);
            throw e;
        }
        transfer.fileDone();
    }

    /** Uses a new channel, because the one of the transfer may be closed. */
    private void removeRemote(String temporary, boolean created, Exception problem) {
        try (var remote = source.open()) {
            if (remote.find(temporary).isPresent()) {
                remote.remove(temporary);
            }
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not remove a temporary file: {}", e.getClass().getSimpleName());
            if (created) {
                problem.addSuppressed(new FilesException(
                        "Sul server potrebbe essere rimasto il file temporaneo " + RemoteFile.visible(temporary)));
            }
        }
    }

    private static int localPermissions(Path file) throws IOException {
        int permissions = 0;
        for (var permission : Files.getPosixFilePermissions(file)) {
            // The constants go from the highest bit (read by owner) to the lowest (execute by others).
            permissions |= 0400 >> permission.ordinal();
        }
        return permissions;
    }

    // --- Downloads ---

    private void download(RemoteFiles remote, Transfer transfer, List<RemoteFile> sources, Path folder,
                          Conflict conflict) throws IOException {
        var steps = new ArrayList<Download>();
        int[] ignored = new int[1];
        for (var chosen : sources) {
            if (chosen.regular() || chosen.folder()) {
                plan(steps, remote, chosen, folder, transfer, ignored, 0);
            } else {
                ignored[0]++;
            }
        }
        transfer.started(steps.stream().map(Download::source)
                .filter(file -> !file.folder()).mapToLong(RemoteFile::size).sum());
        for (int i = 0; i < ignored[0]; i++) {
            transfer.skipped();
        }
        for (var step : steps) {
            checkCancelled(transfer);
            if (step.source().folder()) {
                prepareFolder(step.target());
            } else {
                downloadFile(remote, transfer, step, conflict);
            }
        }
    }

    private static void plan(List<Download> steps, RemoteFiles remote, RemoteFile file, Path folder,
                             Transfer transfer, int[] ignored, int depth) throws IOException {
        checkCancelled(transfer);
        RemoteFiles.checkDepth(depth);
        checkCount(steps.size());
        var target = child(folder, file.name());
        steps.add(new Download(file, target));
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

    /** Refuses links, because the server chooses the names and could use one to leave the folder. */
    private static void prepareFolder(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(path);
        } else if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new FilesException("Esiste già un file o un link con il nome della cartella: " + path);
        }
    }

    private static void downloadFile(RemoteFiles remote, Transfer transfer, Download step, Conflict conflict)
            throws IOException {
        var target = step.target();
        transfer.fileStarted(step.source().name());
        boolean exists = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
        if (exists && conflict == Conflict.SKIP) {
            transfer.skipped();
            return;
        }
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new FilesException("Esiste già una cartella con il nome del file: " + target);
        }
        var temporary = target.resolveSibling(temporaryName());
        try {
            long copied;
            try (var input = remote.read(step.source().path());
                 var output = Files.newOutputStream(temporary, StandardOpenOption.CREATE_NEW,
                         StandardOpenOption.WRITE)) {
                copied = copy(input, output, transfer);
            }
            if (copied < step.source().size()) {
                throw new FilesException("File ricevuto solo in parte: " + step.source().label());
            }
            copyPermissions(step.source(), target, exists, temporary);
            checkCancelled(transfer);
            if (exists) {
                // Replaces a link itself, not the file it points to.
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            } else {
                // Java checks that the name is free, but the check and the move are two separate steps.
                Files.move(temporary, target);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        transfer.fileDone();
    }

    /** Keeps the permissions of a replaced file. For a new one, only keeps it executable by its owner. */
    private static void copyPermissions(RemoteFile source, Path target, boolean exists, Path temporary)
            throws IOException {
        if (exists && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(target));
        } else if ((source.permissions() & 0100) != 0) {
            var permissions = EnumSet.copyOf(Files.getPosixFilePermissions(temporary));
            permissions.add(PosixFilePermission.OWNER_EXECUTE);
            Files.setPosixFilePermissions(temporary, permissions);
        }
    }

    // --- Both directions ---

    private static long copy(InputStream input, OutputStream output, Transfer transfer) throws IOException {
        var buffer = new byte[BUFFER_BYTES];
        long copied = 0;
        for (int read = input.read(buffer); read >= 0; read = input.read(buffer)) {
            checkCancelled(transfer);
            output.write(buffer, 0, read);
            copied += read;
            transfer.advanced(read);
        }
        return copied;
    }

    /** Short, so that it fits even when the real name has the greatest length allowed. */
    private static String temporaryName() {
        return ".tessera-" + UUID.randomUUID() + ".part";
    }

    private static void checkCancelled(Transfer transfer) throws FilesException {
        if (transfer.isCancelled()) {
            throw new FilesException("Trasferimento annullato");
        }
    }

    private static void checkCount(int count) throws FilesException {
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
            case SftpException server -> RemoteFiles.explain("file", server).getMessage();
            case AccessDeniedException denied -> "Permesso negato: " + denied.getFile();
            case NoSuchFileException missing -> "Non esiste: " + missing.getFile();
            case FileAlreadyExistsException existing -> "Esiste già: " + existing.getFile();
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
