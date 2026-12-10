package app.tessilla.ui;

import app.tessilla.settings.EditorSettings;
import app.tessilla.settings.EditorSettings.Editor;
import app.tessilla.settings.Theme;
import app.tessilla.testing.Fx;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static app.tessilla.testing.Fx.run;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EditorsPaneTest {

    private final Themes themes = new Themes();
    private EditorSettings saved;
    private boolean fail;
    private EditorsPane pane;
    private Stage stage;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        run(() -> {
            pane = new EditorsPane(EditorSettings.DEFAULT, List.of("DejaVu Sans Mono"), settings -> {
                if (fail) {
                    throw new IOException("disco pieno");
                }
                saved = settings;
            });
            stage = new Stage();
            stage.setTitle("Tessilla UI test");
            stage.setScene(themes.install(new Scene(pane, 620, 660)));
            stage.show();
        });
    }

    @AfterEach
    void close() throws Exception {
        run(stage::close);
    }

    @Test
    void addsOrdersAndSavesEditors() throws Exception {
        assertFalse(Fx.call(pane::isEditing));
        click("editors-add");
        set("editor-name", "Visual Studio Code");
        set("editor-command", "code --wait {file}");
        set("editor-mask", "*.java;*.sh");
        // The question marks explain the two fields that need it, without a wall of text.
        var explained = Fx.call(() -> pane.lookupAll(".help-icon").stream()
                .map(javafx.scene.Node::getAccessibleText).toList());
        assertEquals(2, explained.size(), () -> explained.toString());
        assertTrue(explained.stream().anyMatch(text -> text.contains("{file}")), () -> explained.toString());
        assertTrue(explained.stream().anyMatch(text -> text.contains("*.txt;*.sh")), () -> explained.toString());
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> themes.set(theme));
            Fx.save(Fx.snapshot(pane), "editors-form-" + theme);
        }
        click("editor-ok");
        assertEquals(List.of("Editor interno", "Visual Studio Code"), labels());
        assertTrue(Fx.call(pane::isEditing));

        // A name used twice is refused, and the form stays open.
        click("editors-add");
        set("editor-name", "visual studio code");
        set("editor-command", "code");
        click("editor-ok");
        assertTrue(text("editor-error").contains("visual studio code"), text("editor-error"));
        click("editor-cancel");
        assertEquals(2, labels().size());

        // The internal editor can move, and change its mask, but not be removed.
        run(() -> table().getSelectionModel().select(0));
        assertTrue(Fx.call(() -> button("editors-remove").isDisabled()));
        click("editors-down");
        assertEquals(List.of("Visual Studio Code", "Editor interno"), labels());
        click("editors-change");
        assertTrue(Fx.call(() -> pane.lookup("#editor-command").isDisabled()));
        set("editor-mask", "*.txt");
        click("editor-ok");

        run(() -> ((CheckBox) pane.lookup("#editors-wrap")).setSelected(true));
        set("editors-tab-size", "8");
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> themes.set(theme));
            Fx.save(Fx.snapshot(pane), "editors-list-" + theme);
        }
        click("editors-save");
        assertEquals(new EditorSettings(List.of(new Editor("Visual Studio Code", "code --wait {file}", "*.java;*.sh"),
                new Editor("", "", "*.txt")), true, 8, "", 14), saved);
        assertEquals("Editor salvati", text("editors-notice"));
        assertFalse(Fx.call(pane::isEditing));

        run(() -> table().getSelectionModel().select(0));
        click("editors-remove");
        assertEquals(List.of("Editor interno"), labels());
        assertTrue(Fx.call(pane::isEditing));
        click("editors-defaults");
        assertEquals(List.of("Editor interno"), labels());
        assertFalse(Fx.call(() -> ((CheckBox) pane.lookup("#editors-wrap")).isSelected()));
        assertTrue(Fx.call(pane::isEditing), "the default values are not saved yet");
    }

    @Test
    void explainsWrongValuesAndFailedSaves() throws Exception {
        set("editors-tab-size", "0");
        click("editors-save");
        assertTrue(text("editors-error").contains("tabulazione"), text("editors-error"));
        assertNull(saved);
        set("editors-tab-size", "4");
        set("editors-font-size", "venti");
        click("editors-save");
        assertFalse(text("editors-error").isEmpty());
        set("editors-font-size", "14");
        fail = true;
        click("editors-save");
        assertTrue(text("editors-error").contains("disco pieno"), text("editors-error"));
        assertEquals("", text("editors-notice"));
    }

    @SuppressWarnings("unchecked")
    private TableView<Editor> table() {
        return (TableView<Editor>) pane.lookup("#editors-table");
    }

    private List<String> labels() throws Exception {
        return Fx.call(() -> table().getItems().stream().map(Editor::label).toList());
    }

    private Button button(String id) {
        return (Button) pane.lookup("#" + id);
    }

    private String text(String id) throws Exception {
        return Fx.call(() -> ((Label) pane.lookup("#" + id)).getText());
    }

    private void set(String id, String value) throws Exception {
        run(() -> ((TextField) pane.lookup("#" + id)).setText(value));
    }

    private void click(String id) throws Exception {
        run(() -> button(id).fire());
    }
}
