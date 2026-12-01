package app.tessera.ui;

import app.tessera.files.PartialFiles;
import app.tessera.files.Places;
import app.tessera.settings.Settings;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleIntegerProperty;

/**
 * What the file panes need. All the windows share it.
 *
 * @param transfers greatest number of files copied at the same time, which open panes follow. Use it
 *                  on the JavaFX thread only.
 */
public record FileTools(FileDialogs dialogs, PartialFiles partials, Places places, IntegerProperty transfers) {

    public FileTools(FileDialogs dialogs, PartialFiles partials, Places places) {
        this(dialogs, partials, places, new SimpleIntegerProperty(Settings.DEFAULT_TRANSFERS));
    }

    /** Remembers nothing after the process ends. */
    public static FileTools inMemory(FileDialogs dialogs) {
        return new FileTools(dialogs, PartialFiles.inMemory(), Places.inMemory());
    }
}
