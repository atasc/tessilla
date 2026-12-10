package app.tessilla.settings;

import app.tessilla.settings.EditorSettings.Editor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EditorSettingsTest {

    @TempDir
    Path directory;

    @Test
    void splitsCommandsLikeASimpleShell() {
        assertEquals(List.of("gedit", "/tmp/a b"), EditorSettings.arguments("gedit", "/tmp/a b"));
        assertEquals(List.of("code", "--wait", "/f"), EditorSettings.arguments("  code   --wait ", "/f"));
        assertEquals(List.of("/opt/My Editor/bin/edit", "--file=/f", "-x"),
                EditorSettings.arguments("'/opt/My Editor/bin/edit' --file={file} -x", "/f"));
        assertEquals(List.of("vi", "", "/f"), EditorSettings.arguments("vi \"\"", "/f"));
        // Nothing is expanded: the shell is not used.
        assertEquals(List.of("echo", "$HOME;rm", "/f"), EditorSettings.arguments("echo $HOME;rm", "/f"));
        assertThrows(IllegalArgumentException.class, () -> EditorSettings.arguments("code \"aperta", "/f"));
        assertThrows(IllegalArgumentException.class, () -> EditorSettings.arguments("   ", "/f"));
    }

    @Test
    void choosesTheFirstEditorWhoseMaskMatches() {
        var scripts = new Editor("Script", "kate", "*.sh; *.PY");
        var all = new Editor("Tutto", "gedit", "*");
        var settings = EditorSettings.DEFAULT.withEditors(List.of(scripts, Editor.INTERNAL, all));
        assertEquals(scripts, settings.editorFor("prova.sh"));
        assertEquals(scripts, settings.editorFor("Prova.py"));
        assertEquals(Editor.INTERNAL, settings.editorFor("leggimi"));
        assertEquals(List.of(scripts, all), settings.external());
        assertTrue(new Editor("x", "x", "file-?.txt").matches("file-1.txt"));
        assertFalse(new Editor("x", "x", "file-?.txt").matches("file-10.txt"));
        assertTrue(new Editor("x", "x", "[a].txt").matches("[a].txt"), "only * and ? are special");
        var onlyText = new Editor("", "", "*.txt");
        var none = EditorSettings.DEFAULT.withEditors(List.of(scripts, onlyText));
        assertTrue(none.editorFor("leggimi").internal(), "without a match the internal editor opens it");
    }

    @Test
    void refusesWrongEditors() {
        assertThrows(IllegalArgumentException.class, () -> new Editor("Nome", "", "*"));
        assertThrows(IllegalArgumentException.class, () -> new Editor("", "gedit", "*"));
        assertThrows(IllegalArgumentException.class, () -> new Editor("Nome", "gedit", " "));
        assertThrows(IllegalArgumentException.class, () -> new Editor("Nome", "gedit 'aperta", "*"));
        var gedit = new Editor("Gedit", "gedit", "*");
        assertThrows(IllegalArgumentException.class, () -> EditorSettings.DEFAULT.withEditors(List.of(gedit)));
        assertThrows(IllegalArgumentException.class, () -> EditorSettings.DEFAULT.withEditors(
                List.of(Editor.INTERNAL, Editor.INTERNAL)));
        assertThrows(IllegalArgumentException.class, () -> EditorSettings.DEFAULT.withEditors(
                List.of(Editor.INTERNAL, gedit, new Editor("GEDIT", "gedit -s", "*"))));
        assertThrows(IllegalArgumentException.class, () -> EditorSettings.DEFAULT.withEditors(
                List.of(Editor.INTERNAL, new Editor("Editor interno", "gedit", "*"))));
        assertThrows(IllegalArgumentException.class, () -> new EditorSettings(List.of(Editor.INTERNAL), false, 0, "",
                14));
        assertThrows(IllegalArgumentException.class, () -> new EditorSettings(List.of(Editor.INTERNAL), false, 4, "",
                2));
    }

    @Test
    void savesTheEditorsAndReadsFilesWithoutThem() throws Exception {
        var file = Files.writeString(directory.resolve("settings.json"),
                "{\"version\":1,\"fontFamily\":\"\",\"fontSize\":20,\"lockMinutes\":7,\"restoreLayout\":false,"
                        + "\"theme\":\"DARK\",\"shortcuts\":{}}");
        var store = new SettingsStore(file);
        var loaded = store.load();
        assertEquals(EditorSettings.DEFAULT, loaded.editors());
        var editors = new EditorSettings(List.of(new Editor("Code", "code --wait", "*.java"), Editor.INTERNAL),
                true, 8, "DejaVu Sans Mono", 16);
        var changed = loaded.withEditors(editors);
        store.save(changed);
        assertEquals(changed, store.load());
        assertEquals(editors, changed.withColors(ColorSettings.DEFAULT).withTransfers(3).withConfirmClose(false)
                .editors(), "lost with the other changes");
        var text = Files.readString(file);
        Files.writeString(file, text.replace("\"tabSize\" : 8", "\"tabSize\" : 99"));
        assertThrows(java.io.IOException.class, store::load);
    }
}
