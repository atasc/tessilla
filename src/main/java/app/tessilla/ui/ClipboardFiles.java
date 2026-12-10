package app.tessilla.ui;

import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DataFormat;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Files and texts in the clipboard of the desktop. Use on the JavaFX thread only. */
final class ClipboardFiles {

    /** Needed by file managers like Nemo and Nautilus, which do not paste a plain list of files. */
    private static final String FILE_MANAGERS = "x-special/gnome-copied-files";

    private ClipboardFiles() {
    }

    static void put(List<Path> files) {
        var known = DataFormat.lookupMimeType(FILE_MANAGERS);
        var content = new ClipboardContent();
        content.putFiles(files.stream().map(Path::toFile).toList());
        content.put(known == null ? new DataFormat(FILE_MANAGERS) : known, ByteBuffer.wrap(
                files.stream().map(file -> file.toUri().toASCIIString().replaceFirst("/$", ""))
                        .collect(Collectors.joining("\n", "copy\n", "")).getBytes(UTF_8)));
        Clipboard.getSystemClipboard().setContent(content);
    }

    static void put(String text) {
        var content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }

    /** The files that can be pasted, or an empty list. */
    static List<Path> get() {
        var clipboard = Clipboard.getSystemClipboard();
        return clipboard.hasFiles() ? clipboard.getFiles().stream().map(File::toPath).toList() : List.of();
    }
}
