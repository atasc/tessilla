package app.tessilla.files;

import app.tessilla.files.PartialFiles.Partial;
import app.tessilla.files.Transfer.Conflict;
import app.tessilla.files.Transfer.Direction;
import app.tessilla.files.Transfer.FileProgress;
import app.tessilla.files.Transfer.Stop;
import app.tessilla.files.TransferJob.Download;
import app.tessilla.files.TransferJob.Step;
import app.tessilla.files.TransferJob.Upload;
import app.tessilla.storage.OwnerOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Arrays;
import java.util.EnumSet;

import static app.tessilla.i18n.Texts.tr;

/**
 * Copies one file. It is written with a temporary name and takes its real name only when it is
 * complete, so an interruption never damages an existing file. A large incomplete file can be
 * continued later, if its end is still equal to the same part of the original.
 */
final class FileCopier {

    private static final Logger LOG = LoggerFactory.getLogger(FileCopier.class);
    private static final int BUFFER_BYTES = 64 * 1024;
    /** Part of an incomplete file that is compared before continuing it. */
    private static final int COMPARED_BYTES = 256 * 1024;

    /** The original is not the same any more, so what was copied is useless. */
    private static final class Changed extends IOException {

        private Changed(String name) {
            super(tr("fileCopier.changed", RemoteFile.visible(name)));
        }
    }

    private final FileSource source;
    private final PartialFiles partials;
    private final Object cleanup = new Object();

    FileCopier(FileSource source, PartialFiles partials) {
        this.source = source;
        this.partials = partials;
    }

    void prepareFolder(RemoteFiles remote, Step step) throws IOException {
        switch (step) {
            case Upload upload -> prepareFolder(remote, upload.target());
            case Download download -> prepareFolder(download.target());
        }
    }

    /** Returns whether the file was copied, and not left out. */
    boolean copy(RemoteFiles remote, Transfer transfer, Step step) throws IOException {
        var name = switch (step) {
            case Upload upload -> upload.source().getFileName().toString();
            case Download download -> download.source().name();
        };
        boolean copied;
        var progress = transfer.fileStarted(name, step.size());
        try {
            copied = switch (step) {
                case Upload upload -> upload(remote, transfer, progress, upload);
                case Download download -> download(remote, transfer, progress, download);
            };
        } finally {
            progress.end();
        }
        if (copied) {
            transfer.job().markDone(step);
            transfer.fileDone();
        } else {
            transfer.skipped();
        }
        return copied;
    }

    /** Deletes a reserved incomplete file. If that is not possible, it can still be found later. */
    void discard(Partial partial) {
        try (var _ = source.hold();
             var remote = partial.key().direction() == Direction.UPLOAD ? source.open() : null) {
            delete(remote, partial);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not remove an incomplete file: {}", e.getClass().getSimpleName());
            partials.release(partial);
        }
    }

    private void delete(RemoteFiles remote, Partial partial) throws IOException {
        if (partial.key().direction() == Direction.DOWNLOAD) {
            Files.deleteIfExists(Path.of(partial.temporary()));
        } else if (remote.find(partial.temporary()).isPresent()) {
            remote.remove(partial.temporary());
        }
        partials.remove(partial);
    }

    // --- Uploads ---

    private static void prepareFolder(RemoteFiles remote, String path) throws IOException {
        var existing = remote.find(path);
        if (existing.isEmpty()) {
            remote.makeFolder(path);
        } else if (!existing.get().folder()) {
            throw new FilesException(tr("fileCopier.remoteFileInPlace", RemoteFile.visible(path)));
        }
    }

    private boolean upload(RemoteFiles remote, Transfer transfer, FileProgress progress, Upload step) throws IOException {
        var name = step.source().getFileName().toString();
        var existing = remote.find(step.target());
        if (!step.expected().allows(existing)
                || existing.isPresent() && transfer.job().conflict() == Conflict.SKIP) {
            return false;
        }
        var original = LocalFiles.find(step.source()).filter(file -> file.regular() && !file.link())
                .orElseThrow(() -> new FilesException(tr("fileCopier.notFile", step.source())));
        var target = step.target();
        int permissions = original.permissions();
        if (existing.isPresent()) {
            if (!existing.get().regular()) {
                throw new FilesException(tr("fileCopier.cannotReplace", RemoteFile.visible(target)));
            }
            if (!remote.canReplace()) {
                throw new FilesException(tr("fileCopier.unsafeReplace", RemoteFile.visible(target)));
            }
            // Replace the file a link points to, not the link, and keep its permissions.
            target = existing.get().link() ? remote.resolve(target) : target;
            permissions = existing.get().permissions();
        }
        var claim = partials.claim(new PartialFiles.Key(source.id(), Direction.UPLOAD, step.source().toString(),
                original.size(), original.modified().toEpochMilli(), target));
        var partial = claim.partial();
        var temporary = partial.temporary();
        boolean created = claim.found();
        try {
            for (var stale : claim.stale()) {
                delete(remote, stale);
            }
            long offset = claim.found() ? reusable(remote, step.source(), original.size(), temporary) : 0;
            if (claim.found() && offset == 0 && remote.find(temporary).isPresent()) {
                remote.remove(temporary);
            }
            progress.reused(offset);
            if (offset == 0 || offset < original.size()) {
                try (var input = openLocal(step.source(), offset);
                     var output = offset == 0 ? remote.create(temporary, original.size())
                             : remote.append(temporary, offset, original.size() - offset)) {
                    created = true;
                    copy(input, output, transfer, progress);
                }
            }
            var now = LocalFiles.find(step.source());
            if (now.isEmpty() || now.get().size() != original.size()
                    || !now.get().modified().equals(original.modified())) {
                throw new Changed(name);
            }
            if (remote.find(temporary).filter(file -> file.size() == original.size()).isEmpty()) {
                throw new FilesException(tr("fileCopier.partlySent", RemoteFile.visible(name)));
            }
            remote.setPermissions(temporary, permissions);
            remote.setModified(temporary, original.modified());
            transfer.checkRunning();
            if (existing.isPresent()) {
                // Almost certainly still the file that was found before a transfer that can take hours.
                if (!step.expected().allows(remote.find(step.target()))) {
                    throw new Changed(name);
                }
                remote.publishOver(temporary, target);
            } else {
                remote.publish(temporary, target);
            }
            partials.remove(partial);
            return true;
        } catch (IOException | RuntimeException e) {
            claim.stale().forEach(partials::release);
            giveUp(remote, transfer, partial, created, e);
            throw e;
        }
    }

    /** Returns how much of a remote incomplete file can be used. */
    private static long reusable(RemoteFiles remote, Path original, long size, String temporary) throws IOException {
        var found = remote.find(temporary).filter(file -> file.regular() && !file.link());
        if (found.isEmpty() || found.get().size() == 0 || found.get().size() > size) {
            return 0;
        }
        long offset = found.get().size();
        int length = (int) Math.min(offset, COMPARED_BYTES);
        try (var copied = remote.read(temporary, offset - length);
             var expected = openLocal(original, offset - length)) {
            return Arrays.equals(copied.readNBytes(length), expected.readNBytes(length)) ? offset : 0;
        }
    }

    // --- Downloads ---

    /** Refuses links, because the server chooses the names and could use one to leave the folder. */
    private static void prepareFolder(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(path);
        } else if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new FilesException(tr("fileCopier.localFileInPlace", path));
        }
    }

    private boolean download(RemoteFiles remote, Transfer transfer, FileProgress progress, Download step) throws IOException {
        var target = step.target();
        var original = step.source();
        boolean exists = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
        if (!step.expected().allows(LocalFiles.find(target))
                || exists && transfer.job().conflict() == Conflict.SKIP) {
            return false;
        }
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new FilesException(tr("fileCopier.folderInPlace", target));
        }
        var claim = partials.claim(new PartialFiles.Key(source.id(), Direction.DOWNLOAD, original.path(),
                original.size(), original.modified().toEpochMilli(), target.toString()));
        var partial = claim.partial();
        var temporary = Path.of(partial.temporary());
        try {
            for (var stale : claim.stale()) {
                delete(null, stale);
            }
            long offset = claim.found() ? reusable(remote, original, temporary) : 0;
            if (offset == 0) {
                Files.deleteIfExists(temporary);
            }
            progress.reused(offset);
            long copied = offset;
            if (offset == 0 || offset < original.size()) {
                try (var input = offset == 0 ? remote.read(original.path()) : remote.read(original.path(), offset);
                     var output = createLocal(temporary, offset)) {
                    copied += copy(input, output, transfer, progress);
                }
            }
            // A file that only grew, like a log, is still good, unless it comes from two attempts.
            if (copied < original.size()) {
                throw new FilesException(tr("fileCopier.partlyReceived", original.label()));
            }
            if (offset > 0 && (copied != original.size() || !isSame(remote, original))) {
                throw new Changed(original.name());
            }
            copyPermissions(original, target, exists, temporary);
            Files.setLastModifiedTime(temporary, FileTime.from(original.modified()));
            transfer.checkRunning();
            if (exists) {
                if (!step.expected().allows(LocalFiles.find(target))) {
                    throw new Changed(original.name());
                }
                // Replaces a link itself, not the file it points to.
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            } else {
                // Java checks that the name is free, but the check and the move are two separate steps.
                Files.move(temporary, target);
            }
            partials.remove(partial);
            return true;
        } catch (IOException | RuntimeException e) {
            claim.stale().forEach(partials::release);
            giveUp(remote, transfer, partial, true, e);
            throw e;
        }
    }

    private static boolean isSame(RemoteFiles remote, RemoteFile original) throws IOException {
        return Expected.same(original).allows(remote.find(original.path()));
    }

    /** Returns how much of a local incomplete file can be used. */
    private static long reusable(RemoteFiles remote, RemoteFile original, Path temporary) throws IOException {
        if (!Files.isRegularFile(temporary, LinkOption.NOFOLLOW_LINKS) || !isSame(remote, original)) {
            return 0;
        }
        long offset = Files.size(temporary);
        if (offset == 0 || offset > original.size()) {
            return 0;
        }
        int length = (int) Math.min(offset, COMPARED_BYTES);
        try (var copied = openLocal(temporary, offset - length);
             var expected = remote.read(original.path(), offset - length)) {
            return Arrays.equals(copied.readNBytes(length), expected.readNBytes(length)) ? offset : 0;
        }
    }

    /** Keeps the permissions of a replaced file. For a new one, only keeps it executable by its owner. */
    private static void copyPermissions(RemoteFile source, Path target, boolean exists, Path temporary)
            throws IOException {
        if (!OwnerOnly.posix()) {
            // Windows has no permission bits to keep.
            return;
        }
        if (exists && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(target));
        } else if ((source.permissions() & 0100) != 0) {
            var permissions = EnumSet.copyOf(Files.getPosixFilePermissions(temporary));
            permissions.add(PosixFilePermission.OWNER_EXECUTE);
            Files.setPosixFilePermissions(temporary, permissions);
        }
    }

    // --- Both directions ---

    /** Keeps the incomplete file if it can be found and continued later, or deletes it. */
    private void giveUp(RemoteFiles used, Transfer transfer, Partial partial, boolean created, Exception problem) {
        boolean useless = transfer.stop() == Stop.CANCEL || problem instanceof Changed;
        if (!useless && partials.isRemembered(partial)) {
            transfer.job().keep(partial);
            partials.release(partial);
            return;
        }
        // Even if the creation seemed to fail, the server may have created the file.
        try {
            if (partial.key().direction() == Direction.DOWNLOAD) {
                delete(null, partial);
            } else if (!deletedWith(used, partial)) {
                // One at a time: many files can fail together, and the server limits the channels.
                synchronized (cleanup) {
                    try (var remote = source.open()) {
                        delete(remote, partial);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not remove a temporary file: {}", e.getClass().getSimpleName());
            partials.release(partial);
            if (created) {
                problem.addSuppressed(new FilesException(tr("fileCopier.leftover",
                        RemoteFile.visible(partial.temporary()))));
            }
        }
    }

    /** Tries with the channel of the copy, which may be closed or in an unknown state. */
    private boolean deletedWith(RemoteFiles used, Partial partial) {
        if (!used.isOpen()) {
            return false;
        }
        try {
            delete(used, partial);
            return true;
        } catch (IOException | RuntimeException e) {
            LOG.debug("The channel of a copy could not remove its incomplete file", e);
            return false;
        }
    }

    private static InputStream openLocal(Path file, long offset) throws IOException {
        var channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        try {
            return Channels.newInputStream(channel.position(offset));
        } catch (IOException | RuntimeException e) {
            try (channel) {
                throw e;
            }
        }
    }

    private static OutputStream createLocal(Path file, long offset) throws IOException {
        if (offset == 0) {
            return Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        }
        var channel = FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            return Channels.newOutputStream(channel.position(offset));
        } catch (IOException | RuntimeException e) {
            try (channel) {
                throw e;
            }
        }
    }

    private static long copy(InputStream input, OutputStream output, Transfer transfer, FileProgress progress)
            throws IOException {
        var buffer = new byte[BUFFER_BYTES];
        long copied = 0;
        for (int read = input.read(buffer); read >= 0; read = input.read(buffer)) {
            transfer.checkRunning();
            output.write(buffer, 0, read);
            copied += read;
            progress.advanced(read);
        }
        return copied;
    }
}
