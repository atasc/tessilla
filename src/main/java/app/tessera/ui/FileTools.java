package app.tessera.ui;

import app.tessera.files.PartialFiles;
import app.tessera.files.Places;

/** What the file panes need. All the windows share it. */
public record FileTools(FileDialogs dialogs, PartialFiles partials, Places places) {

    /** Remembers nothing after the process ends. */
    public static FileTools inMemory(FileDialogs dialogs) {
        return new FileTools(dialogs, PartialFiles.inMemory(), Places.inMemory());
    }
}
