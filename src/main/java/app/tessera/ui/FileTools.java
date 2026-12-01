package app.tessera.ui;

import app.tessera.files.LocalPrograms;
import app.tessera.files.PartialFiles;
import app.tessera.files.Places;
import app.tessera.files.Scratch;
import app.tessera.settings.Settings;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleIntegerProperty;

/**
 * What the file panes need. All the windows share it.
 *
 * @param transfers greatest number of files copied at the same time, which open panes follow. Use it
 *                  on the JavaFX thread only.
 * @param scratch   folders for files that other programs can use. Whoever makes it must close it.
 * @param programs  programs that print and compare
 */
public record FileTools(FileDialogs dialogs, PartialFiles partials, Places places, IntegerProperty transfers,
                        Scratch scratch, LocalPrograms programs) {

    public FileTools(FileDialogs dialogs, PartialFiles partials, Places places, Scratch scratch,
                     LocalPrograms programs) {
        this(dialogs, partials, places, new SimpleIntegerProperty(Settings.DEFAULT_TRANSFERS), scratch, programs);
    }
}
