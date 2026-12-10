package app.tessilla.ui;

import app.tessilla.files.TransferQueue;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static app.tessilla.i18n.Texts.tr;

/**
 * Takes the place of a transfer row while the server says which files exist, and until the user has
 * decided about them. Without it, a slow answer would look as if nothing had happened.
 */
final class UploadCheck extends TaskRow {

    private final Set<Path> sources;
    private final String target;

    UploadCheck(List<Path> sources, String target, Runnable onCancel) {
        super(tr("uploadCheck.title", TransferQueue.describe(
                        sources.stream().map(source -> source.getFileName().toString()).toList())),
                tr("uploadCheck.checking"), onCancel);
        this.sources = Set.copyOf(sources);
        this.target = target;
        getStyleClass().add("upload-check");
    }

    /** Whether it is about the same files, in any order, and the same folder. */
    boolean isFor(List<Path> otherSources, String otherTarget) {
        return target.equals(otherTarget) && sources.equals(Set.copyOf(otherSources));
    }

    /** The server has answered, and now the user must. */
    void waitForUser() {
        pause(tr("uploadCheck.waiting"));
    }
}
