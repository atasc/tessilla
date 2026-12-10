package app.tessilla.ui;

import app.tessilla.files.OperationLog;
import app.tessilla.files.RemoteCopy;
import app.tessilla.files.RemoteFile;
import app.tessilla.files.RemoteFiles;
import app.tessilla.files.Scratch;
import app.tessilla.settings.EditorSettings.Editor;
import app.tessilla.storage.PrivateFile;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import static app.tessilla.i18n.Texts.tr;

/**
 * Remote files open in programs of this computer. Each copy is in a private folder; every time the
 * program saves it, the new contents are uploaded, unless someone else changed the file on the server.
 * The copies are deleted when the pane closes. Use on the JavaFX thread only.
 */
final class ExternalEdits implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(ExternalEdits.class);

    /** Larger files would take long to compare at every check. */
    static final int MAX_BYTES = 64 * 1024 * 1024;
    private static final Duration CHECK_EVERY = Duration.seconds(1);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    /** Where the copies are, and where their changes go. */
    interface Host {

        <T> void request(FilesPane.Request<T> request, Consumer<T> onResult, Consumer<String> onProblem);

        OperationLog log();

        void showProblem(String problem);

        /** Shows what is happening to the changes, or nothing with an empty text. */
        void showStatus(Messages.Kind kind, String text);

        /** Called after each upload. */
        void saved();
    }

    private static final class Edit {
        private final Path folder;
        private final Path file;
        private RemoteCopy copy;
        private Stamp seen;
        private boolean uploading;

        private Edit(Path folder, Path file, RemoteCopy copy, Stamp seen) {
            this.folder = folder;
            this.file = file;
            this.copy = copy;
            this.seen = seen;
        }
    }

    /** Changes when the program saves the file. */
    private record Stamp(FileTime modified, long size) {

        static Optional<Stamp> of(Path file) {
            try {
                return Optional.of(new Stamp(Files.getLastModifiedTime(file), Files.size(file)));
            } catch (NoSuchFileException _) {
                // Some programs save by deleting and writing it again.
                return Optional.empty();
            } catch (IOException e) {
                LOG.debug("Could not check an edited file", e);
                return Optional.empty();
            }
        }
    }

    private final Host host;
    private final FileDialogs dialogs;
    private final Scratch scratch;
    private final ProgramLauncher launcher;
    private final Map<String, Edit> edits = new LinkedHashMap<>();
    private final Timeline checks = new Timeline(new KeyFrame(CHECK_EVERY, _ -> check()));
    private boolean closed;

    ExternalEdits(Host host, FileDialogs dialogs, Scratch scratch, ProgramLauncher launcher) {
        this.host = host;
        this.dialogs = dialogs;
        this.scratch = scratch;
        this.launcher = launcher;
        checks.setCycleCount(Animation.INDEFINITE);
    }

    /** Starts a program on a new copy of a remote file, or on the copy already open. */
    void open(RemoteCopy copy, Editor editor) {
        if (closed) {
            return;
        }
        var edit = edits.get(copy.path());
        try {
            if (edit == null) {
                var folder = scratch.create();
                // The same name, so that the program recognizes the kind of file.
                var file = folder.resolve(RemoteFile.checkName(copy.name()));
                PrivateFile.replace(file, copy.contents());
                edit = new Edit(folder, file, copy, Stamp.of(file).orElse(null));
                edits.put(copy.path(), edit);
                checks.play();
            }
            launcher.start(editor.commandFor(edit.file.toString()));
        } catch (IOException | IllegalArgumentException e) {
            host.showProblem(tr("externalEdits.notStarted", editor.label(), e.getMessage()));
        }
    }

    /** Whether some saved changes are not on the server yet. */
    boolean isBusy() {
        return edits.values().stream().anyMatch(edit -> edit.uploading
                || !Stamp.of(edit.file).equals(Optional.ofNullable(edit.seen)));
    }

    /** Remote paths of the files being edited. */
    List<String> paths() {
        return List.copyOf(edits.keySet());
    }

    /** Looks for changes now, without waiting for the next check. */
    void check() {
        for (var edit : List.copyOf(edits.values())) {
            if (edit.uploading) {
                continue;
            }
            var now = Stamp.of(edit.file);
            if (now.isEmpty() || now.get().equals(edit.seen)) {
                continue;
            }
            byte[] contents;
            try {
                contents = Files.readAllBytes(edit.file);
            } catch (IOException e) {
                // The program may still be writing it: the next check reads it again.
                LOG.debug("Could not read an edited file", e);
                continue;
            }
            edit.seen = now.get();
            if (!edit.copy.contains(contents)) {
                upload(edit, contents, false);
            }
        }
    }

    private void upload(Edit edit, byte[] contents, boolean anyway) {
        edit.uploading = true;
        var current = edit.copy;
        var name = RemoteFile.visible(current.path());
        host.showStatus(Messages.Kind.INFO, tr("externalEdits.uploading", name));
        host.request(remote -> save(remote, current, contents, anyway), saved -> {
            edit.uploading = false;
            if (saved.isPresent()) {
                edit.copy = saved.get();
                host.showStatus(Messages.Kind.SUCCESS, tr("externalEdits.uploaded", name,
                        LocalTime.now().format(TIME)));
                host.saved();
            } else if (dialogs.confirm(tr("externalEdits.confirmReplace", name), tr("textEditorPane.replace"))) {
                upload(edit, contents, true);
            } else {
                host.showStatus(Messages.Kind.WARNING, tr("externalEdits.kept", name));
            }
        }, problem -> {
            edit.uploading = false;
            host.showStatus(Messages.Kind.INFO, "");
            // The changes stay in the copy: the next time the program saves it, they are uploaded again.
            host.showProblem(tr("externalEdits.notSaved", name, problem));
        });
    }

    private Optional<RemoteCopy> save(RemoteFiles remote, RemoteCopy copy, byte[] contents, boolean anyway)
            throws IOException {
        var operation = host.log().start(tr("externalEdits.upload"), copy.path());
        var outcome = OperationLog.Outcome.FAILED;
        var detail = tr("textEditorPane.failed");
        try {
            var saved = copy.save(remote, contents, anyway);
            outcome = saved.isPresent() ? OperationLog.Outcome.DONE : OperationLog.Outcome.SKIPPED;
            detail = saved.isPresent() ? "" : tr("textEditorPane.changed");
            return saved;
        } catch (IOException | RuntimeException e) {
            detail = e.getMessage() == null ? detail : e.getMessage();
            throw e;
        } finally {
            operation.end(outcome, detail);
        }
    }

    /** Stops looking for changes and deletes the copies, which may contain secrets. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        checks.stop();
        host.showStatus(Messages.Kind.INFO, "");
        edits.values().forEach(edit -> scratch.remove(edit.folder));
        edits.clear();
    }
}
