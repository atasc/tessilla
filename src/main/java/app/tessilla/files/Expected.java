package app.tessilla.files;

import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * What must be in the place of a file before it is replaced or deleted. It protects changes made
 * after the user looked at a preview.
 */
record Expected(boolean anything, Optional<? extends FileEntry> entry) {

    static final Expected ANYTHING = new Expected(true, Optional.empty());
    static final Expected NOTHING = new Expected(false, Optional.empty());

    static Expected same(FileEntry entry) {
        return new Expected(false, Optional.of(entry));
    }

    boolean allows(Optional<? extends FileEntry> found) {
        if (anything) {
            return true;
        }
        if (entry.isEmpty() || found.isEmpty()) {
            return entry.isEmpty() && found.isEmpty();
        }
        var before = entry.get();
        var now = found.get();
        return before.link() == now.link() && before.folder() == now.folder() && before.regular() == now.regular()
                && (before.folder() || before.size() == now.size()
                // Some protocols only have whole seconds.
                && before.modified().truncatedTo(ChronoUnit.SECONDS)
                .equals(now.modified().truncatedTo(ChronoUnit.SECONDS)));
    }
}
