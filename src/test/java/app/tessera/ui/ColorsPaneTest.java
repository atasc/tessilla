package app.tessera.ui;

import app.tessera.settings.ColorSettings;
import app.tessera.settings.TerminalColors;
import app.tessera.settings.Theme;
import app.tessera.terminal.ColorSchemes;
import app.tessera.testing.Fx;
import app.tessera.testing.IsolatedInput;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class ColorsPaneTest {

    private final List<ColorSettings> saved = new ArrayList<>();
    private final List<String> questions = new ArrayList<>();
    private final Themes themes = new Themes();
    private boolean answer = true;
    private boolean fail;
    private ColorsPane pane;
    private Stage stage;
    private IsolatedInput input;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        run(() -> {
            pane = new ColorsPane(ColorSettings.DEFAULT, true, colors -> {
                if (fail) {
                    throw new IOException("disco pieno");
                }
                saved.add(colors);
            }, question -> {
                questions.add(question);
                return answer;
            });
            stage = new Stage();
            input = new IsolatedInput(stage);
            stage.setTitle("Tessera UI test");
            stage.setScene(themes.install(new Scene(pane, 620, 660)));
            stage.show();
        });
    }

    @AfterEach
    void close() throws Exception {
        run(stage::close);
    }

    @Test
    void choosesASchemeForEachTheme() throws Exception {
        assertEquals("Tessera scuro", currentName());
        assertEquals(1 + ColorSchemes.community().size(), list().getItems().size());
        search("dracula");
        assertTrue(Fx.call(() -> list().getItems().stream().allMatch(s -> s.name().toLowerCase().contains("dracula"))));
        var dracula = list().getItems().getFirst();

        // Moving in the list changes nothing, until the user confirms.
        search("");
        key(KeyCode.DOWN);
        key(KeyCode.DOWN);
        assertEquals(List.of(), saved);
        key(KeyCode.ENTER);
        assertEquals(ColorSchemes.community().get(1), saved.getLast().dark());
        search("dracula");
        click(0);
        assertEquals(dracula, saved.getLast().dark());
        assertNull(saved.getLast().light());
        assertEquals(dracula.name(), currentName());

        mode("mode-light");
        assertEquals("Tessera chiaro", currentName());
        search("3024 day");
        click(0);
        assertEquals("3024 Day", saved.getLast().light().name());
        assertEquals(dracula, saved.getLast().dark());
        search("");
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> themes.set(theme));
            Thread.sleep(300);
            Fx.save(Fx.snapshot(pane), "colors-list-" + theme);
        }

        // Going back to the scheme of Tessera saves no copy of it.
        search("tessera");
        click(0);
        assertNull(saved.getLast().light());
        // One of the modes is always selected.
        mode("mode-light");
        assertTrue(Fx.call(() -> ((ToggleButton) pane.lookup("#mode-light")).isSelected()));
        search("non esiste");
        assertEquals(0, list().getItems().size());
    }

    @Test
    void savesThePaletteOptionsAndUndoesFailedSaves() throws Exception {
        assertTrue(Fx.call(() -> box("palette-harmonious").isDisabled()));
        run(() -> box("palette-generate").fire());
        run(() -> box("palette-harmonious").fire());
        assertEquals(ColorSettings.DEFAULT.withPalette(true, true), saved.getLast());

        fail = true;
        run(() -> box("palette-harmonious").fire());
        assertTrue(error().contains("disco pieno"));
        assertTrue(Fx.call(() -> box("palette-harmonious").isSelected()));
        click(1);
        assertEquals("Tessera scuro", currentName());
        assertEquals(2, saved.size());
        fail = false;
        click(1);
        assertEquals("", error());
        assertEquals(3, saved.size());
    }

    @Test
    void editingMakesACopyAndOnlyCustomSchemesCanChange() throws Exception {
        search("adventuretime");
        click(0);
        var original = saved.getLast().dark();
        press("edit-scheme");
        assertEquals("AdventureTime (modificato)", name().getText());
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> themes.set(theme));
            Thread.sleep(300);
            Fx.save(Fx.snapshot(pane), "colors-editor-" + theme);
        }
        pick(1, Color.web("#102030"));
        write(" ");
        press("save-scheme");
        assertEquals("Scrivi un nome per lo schema", error());
        write("adventuretime");
        press("save-scheme");
        assertTrue(error().contains("schema di Tessera"), error());
        write("Mio");
        press("save-scheme");
        assertEquals("", error());
        var mine = saved.getLast().dark();
        assertEquals(new TerminalColors("Mio", original.foreground(), "#102030", original.cursor(),
                original.colors()), mine);
        assertEquals(List.of(mine), saved.getLast().custom());
        assertTrue(ColorSchemes.community().contains(original), "the original must not change");

        // The light theme uses it too, so the change reaches both.
        mode("mode-light");
        search("mio");
        click(0);
        press("edit-scheme");
        assertEquals("Mio", name().getText());
        pick(0, Color.web("#ffffff", 0.5));
        press("save-scheme");
        var changed = saved.getLast();
        assertEquals("#ffffff", changed.light().foreground());
        assertEquals(changed.light(), changed.dark());
        assertEquals(List.of(changed.light()), changed.custom());

        press("edit-scheme");
        write("Altro");
        press("cancel-scheme");
        assertEquals(changed, saved.getLast());

        // A second scheme cannot take the name of the first one.
        search("tessera");
        click(0);
        press("edit-scheme");
        write("MIO");
        press("save-scheme");
        assertEquals("Hai già uno schema con questo nome", error());
        press("cancel-scheme");

        search("mio");
        answer = false;
        pressDelete();
        assertEquals(1, questions.size());
        assertEquals(1, saved.getLast().custom().size());
        answer = true;
        pressDelete();
        assertEquals(List.of(), saved.getLast().custom());
        assertEquals("Mio", saved.getLast().dark().name(), "a scheme in use stays until another one is chosen");
        search("dracula");
        assertFalse(Fx.call(() -> visibleDelete() != null), "the schemes of Tessera cannot be deleted");
    }

    /** For example, after importing a backup. */
    @Test
    void colorsSavedElsewhereCloseTheEditor() throws Exception {
        assertFalse(Fx.call(pane::isEditing));
        press("edit-scheme");
        assertTrue(Fx.call(pane::isEditing), "the synchronization must wait");
        press("cancel-scheme");
        assertFalse(Fx.call(pane::isEditing));
        press("edit-scheme");
        var imported = ColorSettings.DEFAULT.withScheme(true, ColorSchemes.community().getFirst());
        run(() -> pane.show(imported));
        assertEquals(ColorSchemes.community().getFirst().name(), currentName());
        run(() -> box("palette-generate").fire());
        assertEquals(imported.withPalette(true, false), saved.getLast());
    }

    @SuppressWarnings("unchecked")
    private ListView<TerminalColors> list() {
        return (ListView<TerminalColors>) pane.lookup("#scheme-list");
    }

    private CheckBox box(String id) {
        return (CheckBox) pane.lookup("#" + id);
    }

    private TextField name() throws Exception {
        return Fx.call(() -> (TextField) pane.lookup("#scheme-name"));
    }

    private void write(String text) throws Exception {
        var field = name();
        run(() -> field.setText(text));
    }

    private void pick(int index, Color color) throws Exception {
        run(() -> {
            var picker = (ColorPicker) pane.lookup("#scheme-color-" + index);
            picker.setValue(color);
            picker.getOnAction().handle(null);
        });
    }

    private void search(String text) throws Exception {
        run(() -> {
            ((TextField) pane.lookup("#scheme-search")).setText(text);
            pane.applyCss();
            pane.layout();
        });
    }

    private void mode(String id) throws Exception {
        run(() -> ((ToggleButton) pane.lookup("#" + id)).fire());
    }

    private void press(String id) throws Exception {
        run(() -> {
            ((Button) pane.lookup("#" + id)).fire();
            pane.applyCss();
            pane.layout();
        });
    }

    private Button visibleDelete() {
        pane.applyCss();
        pane.layout();
        return pane.lookupAll(".delete-scheme").stream().map(Button.class::cast)
                .filter(button -> button.isVisible() && cellOf(button).getItem() != null).findFirst().orElse(null);
    }

    private static ListCell<?> cellOf(javafx.scene.Node node) {
        var parent = node.getParent();
        while (!(parent instanceof ListCell<?>)) {
            parent = parent.getParent();
        }
        return (ListCell<?>) parent;
    }

    private void pressDelete() throws Exception {
        run(() -> visibleDelete().fire());
    }

    private void key(KeyCode code) throws Exception {
        run(() -> input.send(list(), new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false)));
    }

    private void click(int row) throws Exception {
        run(() -> {
            pane.applyCss();
            pane.layout();
            list().scrollTo(0);
            pane.layout();
            var cell = pane.lookupAll(".list-cell").stream().map(ListCell.class::cast)
                    .filter(candidate -> candidate.getIndex() == row && candidate.isVisible())
                    .findFirst().orElseThrow();
            var point = cell.localToScene(5, 5);
            for (var type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
                input.send(cell, new MouseEvent(type, point.getX(), point.getY(), 0, 0, MouseButton.PRIMARY, 1,
                        false, false, false, false, type == MouseEvent.MOUSE_PRESSED, false, false, false, false,
                        true, null));
            }
        });
    }

    private String currentName() throws Exception {
        return Fx.call(() -> ((Label) pane.lookup("#current-scheme")).getText());
    }

    private String error() throws Exception {
        return Fx.call(() -> ((Label) pane.lookup("#colors-error")).getText());
    }

    private static void run(Runnable action) throws Exception {
        Fx.call(() -> {
            action.run();
            return null;
        });
    }
}
