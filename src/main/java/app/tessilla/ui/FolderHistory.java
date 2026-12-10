package app.tessilla.ui;

import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The folders opened in a list of files, to go back and forward among them. A step is taken only
 * when the folder has really been opened: one that cannot be opened leaves the history as it was.
 */
final class FolderHistory {

    static final int MAX = 100;

    private final List<String> folders = new ArrayList<>();
    private final ReadOnlyBooleanWrapper canGoBack = new ReadOnlyBooleanWrapper();
    private final ReadOnlyBooleanWrapper canGoForward = new ReadOnlyBooleanWrapper();
    private int current = -1;
    /** Position of the folder asked for by going back or forward, or -1. */
    private int asked = -1;

    /** Records the folder that is now open. */
    void opened(String folder) {
        if (folder.isEmpty()) {
            return;
        }
        if (asked >= 0 && folders.get(asked).equals(folder)) {
            current = asked;
        } else if (current < 0 || !folders.get(current).equals(folder)) {
            // A new way: the folders that came after the current one are forgotten.
            folders.subList(current + 1, folders.size()).clear();
            folders.add(folder);
            if (folders.size() > MAX) {
                folders.removeFirst();
            }
            current = folders.size() - 1;
        }
        asked = -1;
        update();
    }

    /** The folder to open to go back, if there is one. */
    Optional<String> back() {
        return ask(current - 1);
    }

    /** The folder to open to go forward, if there is one. */
    Optional<String> forward() {
        return ask(current + 1);
    }

    ReadOnlyBooleanProperty canGoBackProperty() {
        return canGoBack.getReadOnlyProperty();
    }

    ReadOnlyBooleanProperty canGoForwardProperty() {
        return canGoForward.getReadOnlyProperty();
    }

    private Optional<String> ask(int position) {
        if (position < 0 || position >= folders.size()) {
            return Optional.empty();
        }
        asked = position;
        return Optional.of(folders.get(position));
    }

    private void update() {
        canGoBack.set(current > 0);
        canGoForward.set(current < folders.size() - 1);
    }
}
