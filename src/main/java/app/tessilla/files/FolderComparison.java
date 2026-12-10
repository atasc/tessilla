package app.tessilla.files;

import app.tessilla.files.Transfer.Direction;
import app.tessilla.files.TransferJob.Download;
import app.tessilla.files.TransferJob.Plan;
import app.tessilla.files.TransferJob.Step;
import app.tessilla.files.TransferJob.Upload;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static app.tessilla.i18n.Texts.tr;

/**
 * The differences between a local and a remote folder, and how to make the second like the first.
 * Nothing changes until {@link #apply}, which does only what was chosen, and leaves out everything
 * that is no longer as it was during the comparison.
 *
 * <p>If any folder cannot be read the comparison fails, because what is not seen would look like
 * something to delete. Links and special files are never touched, on either side, and neither is
 * anything with the same name on the other side.
 */
public final class FolderComparison {

    /** File systems and protocols round the times in different ways. */
    private static final Duration SAME_TIME = Duration.ofSeconds(2);

    public enum Kind {
        /** Only in the source. */
        NEW,
        CHANGED,
        /** Changed, but the one that would be replaced is more recent. */
        TARGET_NEWER,
        /** Only in the target, so it can only be deleted. */
        EXTRA,
        /** A file on one side and a folder on the other. Nothing can be done. */
        CONFLICT
    }

    /** @param path relative to both folders, with {@code /} as separator */
    public record Difference(Kind kind, String path, Optional<FileEntry> source, Optional<FileEntry> target) {

        public boolean folder() {
            return source.or(() -> target).orElseThrow().folder();
        }
    }

    /** What a side contains, by relative path. */
    private record Side(TreeMap<String, FileEntry> entries, Set<String> untouched) {

        private Side() {
            this(new TreeMap<>(), new HashSet<>());
        }

        /** Returns whether it is a folder to look into. */
        private boolean add(String path, FileEntry entry) throws FilesException {
            TransferQueue.checkCount(entries.size() + untouched.size());
            if (entry.link() || !entry.folder() && !entry.regular() || PartialFiles.isPartialName(entry.name())) {
                untouched.add(path);
                return false;
            }
            entries.put(path, entry);
            return entry.folder();
        }
    }

    private final Direction direction;
    private final Path local;
    private final String remote;
    private final List<Difference> differences;
    private final int equal;
    private final int ignored;

    private FolderComparison(Direction direction, Path local, String remote, List<Difference> differences,
                             int equal, int ignored) {
        this.direction = direction;
        this.local = local;
        this.remote = remote;
        this.differences = List.copyOf(differences);
        this.equal = equal;
        this.ignored = ignored;
    }

    /**
     * Compares two folders and everything inside them.
     *
     * @param direction UPLOAD to make the remote folder like the local one, or DOWNLOAD for the opposite
     * @param sizeOnly  whether files with the same size count as equal, also if their times differ
     */
    public static FolderComparison compare(RemoteFiles files, Path local, String remote, Direction direction,
                                           boolean sizeOnly) throws IOException {
        var realLocal = LocalFiles.resolve(local);
        var realRemote = files.resolve(remote);
        var here = new Side();
        scan(here, realLocal, "", 0);
        var there = new Side();
        scan(there, files, realRemote, "", 0);
        boolean upload = direction == Direction.UPLOAD;
        return compare(direction, realLocal, realRemote, upload ? here : there, upload ? there : here, sizeOnly);
    }

    private static void scan(Side side, Path folder, String path, int depth) throws IOException {
        RemoteFiles.checkDepth(depth);
        for (var entry : LocalFiles.list(folder)) {
            var inside = inside(path, entry.name());
            if (side.add(inside, entry)) {
                scan(side, entry.path(), inside, depth + 1);
            }
        }
    }

    private static void scan(Side side, RemoteFiles files, String folder, String path, int depth)
            throws IOException {
        RemoteFiles.checkDepth(depth);
        for (var entry : files.list(folder)) {
            var inside = inside(path, entry.name());
            if (side.add(inside, entry)) {
                scan(side, files, entry.path(), inside, depth + 1);
            }
        }
    }

    private static FolderComparison compare(Direction direction, Path local, String remote, Side source,
                                            Side target, boolean sizeOnly) {
        var untouched = new HashSet<>(source.untouched());
        untouched.addAll(target.untouched());
        int ignored = untouched.size();
        // A folder that holds something untouched cannot become empty, so it must not be deleted.
        var kept = new HashSet<String>();
        untouched.forEach(path -> kept.addAll(parents(path)));

        var paths = new TreeSet<>(source.entries().keySet());
        paths.addAll(target.entries().keySet());
        var differences = new ArrayList<Difference>();
        int equal = 0;
        for (var path : paths) {
            if (!untouched.isEmpty()
                    && (untouched.contains(path) || parents(path).stream().anyMatch(untouched::contains))) {
                continue;
            }
            var from = Optional.ofNullable(source.entries().get(path));
            var to = Optional.ofNullable(target.entries().get(path));
            var kind = kind(from, to, sizeOnly);
            if (kind.isEmpty()) {
                equal++;
                continue;
            }
            if (kind.get() == Kind.CONFLICT) {
                // What is inside the folder has no place on the other side.
                untouched.add(path);
                kept.addAll(parents(path));
            }
            if (kind.get() != Kind.EXTRA || !kept.contains(path)) {
                differences.add(new Difference(kind.get(), path, from, to));
            }
        }
        return new FolderComparison(direction, local, remote, differences, equal, ignored);
    }

    private static Optional<Kind> kind(Optional<FileEntry> from, Optional<FileEntry> to, boolean sizeOnly) {
        if (from.isEmpty() || to.isEmpty()) {
            return Optional.of(to.isEmpty() ? Kind.NEW : Kind.EXTRA);
        }
        var source = from.get();
        var target = to.get();
        if (source.folder() != target.folder()) {
            return Optional.of(Kind.CONFLICT);
        }
        var newer = Duration.between(source.modified(), target.modified());
        if (source.folder() || source.size() == target.size()
                && (sizeOnly || newer.abs().compareTo(SAME_TIME) <= 0)) {
            return Optional.empty();
        }
        return Optional.of(newer.compareTo(SAME_TIME) > 0 ? Kind.TARGET_NEWER : Kind.CHANGED);
    }

    private static String inside(String folder, String name) {
        return folder.isEmpty() ? name : folder + "/" + name;
    }

    /** The folders that contain a relative path, without the first one. */
    private static List<String> parents(String path) {
        var parents = new ArrayList<String>();
        for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
            parents.add(path.substring(0, slash));
        }
        return parents;
    }

    public Direction direction() {
        return direction;
    }

    public Path local() {
        return local;
    }

    public String remote() {
        return remote;
    }

    public List<Difference> differences() {
        return differences;
    }

    /** Number of files and folders that are already equal. */
    public int equal() {
        return equal;
    }

    /** Number of links, special files and incomplete transfers, which are left as they are. */
    public int ignored() {
        return ignored;
    }

    /**
     * Copies and deletes exactly the chosen differences. Deletes only after all the copies are
     * complete, and deletes folders only if they are empty.
     */
    public Transfer apply(TransferQueue queue, Collection<Difference> chosen) {
        if (!differences.containsAll(chosen)
                || chosen.stream().anyMatch(difference -> difference.kind() == Kind.CONFLICT)) {
            throw new IllegalArgumentException("These differences cannot be applied");
        }
        var copies = chosen.stream().filter(difference -> difference.kind() != Kind.EXTRA).toList();
        var deletions = chosen.stream().filter(difference -> difference.kind() == Kind.EXTRA)
                .sorted(Comparator.comparing(Difference::path).reversed()).toList();
        return queue.run(direction, tr("folderComparison.sync"), (files, transfer) -> {
            var steps = steps(copies);
            checkPlaces(files, transfer, copies);
            return new Plan(steps, 0);
        }, (files, transfer) -> {
            for (var difference : deletions) {
                transfer.checkRunning();
                checkPlaces(files, transfer, List.of(difference));
                var operation = queue.log().start(tr("common.delete"), direction == Direction.UPLOAD
                        ? remotePath(difference.path()) : localPath(difference.path()).toString());
                var outcome = OperationLog.Outcome.FAILED;
                var detail = tr("folderComparison.notDeleted");
                try {
                    boolean deleted = delete(files, difference);
                    outcome = deleted ? OperationLog.Outcome.DONE : OperationLog.Outcome.SKIPPED;
                    detail = "";
                    if (!deleted) {
                        transfer.skipped();
                    }
                } catch (IOException | RuntimeException e) {
                    detail = e.getMessage() == null ? detail : e.getMessage();
                    throw e;
                } finally {
                    operation.end(outcome, detail);
                }
            }
        });
    }

    /** Adds the new folders that the chosen files need, even if they were not chosen. */
    private List<Step> steps(List<Difference> copies) throws FilesException {
        Map<String, Difference> all = new TreeMap<>();
        var newFolders = new TreeMap<String, Difference>();
        differences.stream().filter(difference -> difference.kind() == Kind.NEW && difference.folder())
                .forEach(difference -> newFolders.put(difference.path(), difference));
        for (var difference : copies) {
            parents(difference.path()).stream().filter(newFolders::containsKey)
                    .forEach(parent -> all.put(parent, newFolders.get(parent)));
            all.put(difference.path(), difference);
        }
        var steps = new ArrayList<Step>();
        for (var difference : all.values()) {
            var source = difference.source().orElseThrow();
            var expected = difference.folder() ? Expected.ANYTHING
                    : difference.target().map(Expected::same).orElse(Expected.NOTHING);
            steps.add(direction == Direction.UPLOAD
                    ? new Upload(((LocalFile) source).path(), remotePath(difference.path()), difference.folder(),
                    difference.folder() ? 0 : source.size(), expected)
                    : new Download((RemoteFile) source, localPath(difference.path()), difference.folder(), expected));
        }
        return steps;
    }

    /** Checks that no folder has become a link, which would lead somewhere else. */
    private void checkPlaces(RemoteFiles files, Transfer transfer, List<Difference> chosen) throws IOException {
        var checked = new HashSet<String>();
        checkRoot(files);
        for (var difference : chosen) {
            for (var parent : parents(difference.path())) {
                if (!checked.add(parent)) {
                    continue;
                }
                transfer.checkRunning();
                boolean moved;
                if (direction == Direction.UPLOAD) {
                    moved = files.find(remotePath(parent)).filter(RemoteFile::link).isPresent();
                } else {
                    moved = Files.isSymbolicLink(localPath(parent));
                }
                if (moved || direction == Direction.UPLOAD && Files.isSymbolicLink(localPath(parent))) {
                    throw changed(parent);
                }
            }
        }
    }

    private void checkRoot(RemoteFiles files) throws IOException {
        if (!files.resolve(remote).equals(remote) || !LocalFiles.resolve(local).equals(local)) {
            throw changed(direction == Direction.UPLOAD ? remote : local.toString());
        }
    }

    private static FilesException changed(String path) {
        return new FilesException(tr("folderComparison.changed", RemoteFile.visible(path)));
    }

    /** Returns false, without deleting, if it is not the same as before or the folder is not empty. */
    private boolean delete(RemoteFiles files, Difference difference) throws IOException {
        var expected = Expected.same(difference.target().orElseThrow());
        if (direction == Direction.UPLOAD) {
            var path = remotePath(difference.path());
            var found = files.find(path);
            if (found.isEmpty()) {
                return true;
            }
            if (!expected.allows(found) || difference.folder() && !files.list(path).isEmpty()) {
                return false;
            }
            if (difference.folder()) {
                files.removeFolder(path);
            } else {
                files.remove(path);
            }
            return true;
        }
        var path = localPath(difference.path());
        var found = LocalFiles.find(path);
        if (found.isEmpty()) {
            return true;
        }
        if (!expected.allows(found) || Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                && !LocalFiles.list(path).isEmpty()) {
            return false;
        }
        // Fails if it is a folder that is not empty.
        Files.delete(path);
        return true;
    }

    private String remotePath(String path) {
        return RemoteFiles.join(remote, path);
    }

    private Path localPath(String path) throws FilesException {
        var result = local;
        for (var name : path.split("/")) {
            result = TransferQueue.child(result, name);
        }
        return result;
    }
}
