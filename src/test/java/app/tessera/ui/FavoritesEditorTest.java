package app.tessera.ui;

import app.tessera.files.Places.Favorites;
import app.tessera.settings.Theme;
import app.tessera.testing.Fx;
import app.tessera.testing.IsolatedInput;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class FavoritesEditorTest {

    private final Themes themes = new Themes();
    private FavoritesEditor editor;
    private Stage stage;
    private IsolatedInput input;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @AfterEach
    void close() throws Exception {
        if (stage != null) {
            run(stage::close);
        }
    }

    @Test
    void addsChangesAndDeletes() throws Exception {
        open(new Favorites(List.of("/a", "/b"), List.of()), false, "/etc/httpd");
        assertEquals("/etc/httpd", path());
        press("own-add");
        assertEquals(List.of("/a", "/b", "/etc/httpd"), own());
        press("own-add");
        assertEquals("Questa cartella è già nell'elenco", problem());
        for (var wrong : List.of("", "  ", "relativa", "~/sito")) {
            type(wrong);
            press("own-add");
            assertEquals("Scrivi un percorso completo, che inizia con /", problem(), wrong);
        }
        type(" /var/log// ");
        run(() -> input.send(editor.lookup("#favorite-path"),
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false)));
        assertEquals(List.of("/a", "/b", "/etc/httpd", "/var/log"), own());
        assertEquals("", problem());

        select("own", 1);
        assertEquals("/b", path());
        assertTrue(disabled("own-change"), "there is nothing to change");
        type("/a");
        press("own-change");
        assertEquals("Questa cartella è già nell'elenco", problem());
        type("/opt/api");
        press("own-change");
        assertEquals(List.of("/a", "/opt/api", "/etc/httpd", "/var/log"), own());
        assertEquals(Optional.of("/opt/api"), Fx.call(editor::selected));

        select("own", 0, 2);
        assertTrue(disabled("own-change"));
        assertEquals(Optional.empty(), Fx.call(editor::selected));
        key("own", KeyCode.DELETE, false);
        assertEquals(List.of("/opt/api", "/var/log"), own());
        press("own-delete");
        press("own-delete");
        assertEquals(List.of(), own());
        assertTrue(disabled("own-delete"));
        assertTrue(disabled("own-sort"));
    }

    @Test
    void changesTheOrder() throws Exception {
        open(new Favorites(List.of("/d", "/b", "/C", "/a"), List.of()), false, "");
        assertTrue(disabled("own-up") && disabled("own-down"));
        select("own", 0);
        assertTrue(disabled("own-up"));
        press("own-down");
        assertEquals(List.of("/b", "/d", "/C", "/a"), own());
        assertEquals(Optional.of("/d"), Fx.call(editor::selected), "the folder stays selected");
        key("own", KeyCode.UP, true);
        assertEquals(List.of("/d", "/b", "/C", "/a"), own());

        // Several folders together: those that cannot move wait for the others.
        select("own", 0, 2, 3);
        press("own-up");
        assertEquals(List.of("/d", "/C", "/a", "/b"), own());
        assertTrue(disabled("own-up"));
        key("own", KeyCode.DOWN, true);
        assertEquals(List.of("/b", "/d", "/C", "/a"), own());
        assertTrue(disabled("own-down"));
        key("own", KeyCode.DOWN, true);
        assertEquals(List.of("/b", "/d", "/C", "/a"), own());

        select("own", 1);
        press("own-sort");
        assertEquals(List.of("/a", "/b", "/C", "/d"), own());
        assertEquals(Optional.of("/d"), Fx.call(editor::selected));
    }

    @Test
    void movesFoldersBetweenAHostAndAllOfThem() throws Exception {
        open(new Favorites(List.of("/a", "/b", "/c"), List.of("/b")), false, "/x");
        select("own", 1, 2);
        press("own-move");
        assertEquals(new Favorites(List.of("/a"), List.of("/b", "/c")), Fx.call(editor::toFavorites));
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> {
                themes.set(theme);
                tabs().getSelectionModel().select(1);
                editor.applyCss();
                editor.layout();
            });
            select("shared", 0);
            Fx.save(Fx.snapshot(editor), "favorites-" + theme);
        }
        assertEquals(Optional.of("/b"), Fx.call(editor::selected), "the selected one is in the list that is shown");
        press("shared-move");
        assertEquals(new Favorites(List.of("/a", "/b"), List.of("/c")), Fx.call(editor::toFavorites));
        type("/nuova");
        press("shared-add");
        assertEquals(List.of("/c", "/nuova"), Fx.call(() -> editor.toFavorites().shared()));
    }

    @Test
    void thisComputerHasNoSharedFavorites() throws Exception {
        open(new Favorites(List.of("/a"), List.of()), true, "");
        assertNull(Fx.call(() -> editor.lookup("#favorites-shared")));
        assertNull(Fx.call(() -> editor.lookup("#favorites-own-move")));
        type("~/sito/");
        press("own-add");
        assertEquals(new Favorites(List.of("/a", System.getProperty("user.home") + "/sito"), List.of()),
                Fx.call(editor::toFavorites));
    }

    /** With the real window. */
    @Test
    void theWindowKeepsTheChangesIfTheyCannotBeSaved() throws Exception {
        var start = new Favorites(List.of("/a", "/b"), List.of());
        run(() -> {
            stage = new Stage();
            stage.setScene(themes.install(new Scene(new Label("prova"), 300, 200)));
            stage.show();
        });
        var attempts = new ArrayList<Favorites>();
        var opened = Fx.call(() -> {
            Platform.runLater(() -> {
                var pane = dialog();
                var open = button(pane, "Salva e apri");
                assertTrue(open.isDisabled());
                assertTrue(button(pane, "Salva").isDefaultButton());
                var list = (ListView<?>) pane.lookup("#favorites-own");
                list.getSelectionModel().clearAndSelect(0);
                ((Button) pane.lookup("#favorites-own-down")).fire();
                assertFalse(open.isDisabled());
                open.fire();
                assertEquals("Preferiti non salvati: disco pieno",
                        ((Label) pane.lookup("#favorite-problem")).getText());
                assertTrue(pane.getScene().getWindow().isShowing(), "the changes must not be lost");
                open.fire();
            });
            return new WindowFileDialogs(() -> stage, themes).editFavorites(start, false, "", favorites -> {
                attempts.add(favorites);
                if (attempts.size() == 1) {
                    throw new IOException("disco pieno");
                }
            });
        });
        var expected = new Favorites(List.of("/b", "/a"), List.of());
        assertEquals(List.of(expected, expected), attempts);
        assertEquals(Optional.of("/a"), opened);

        attempts.clear();
        for (var answer : List.of("Annulla", "Salva")) {
            assertEquals(Optional.empty(), Fx.call(() -> {
                Platform.runLater(() -> {
                    ((ListView<?>) dialog().lookup("#favorites-own")).getSelectionModel().clearAndSelect(0);
                    button(dialog(), answer).fire();
                });
                return new WindowFileDialogs(() -> stage, themes).editFavorites(start, false, "", attempts::add);
            }), answer);
            assertEquals(answer.equals("Salva") ? 1 : 0, attempts.size(), answer);
        }
    }

    private static DialogPane dialog() {
        return Window.getWindows().stream().map(window -> window.getScene().getRoot())
                .filter(DialogPane.class::isInstance).map(DialogPane.class::cast).findFirst().orElseThrow();
    }

    private static Button button(DialogPane pane, String text) {
        return pane.getButtonTypes().stream().filter(type -> type.getText().equals(text)
                        && type.getButtonData() != ButtonBar.ButtonData.HELP)
                .map(type -> (Button) pane.lookupButton(type)).findFirst().orElseThrow();
    }

    private void open(Favorites favorites, boolean local, String here) throws Exception {
        run(() -> {
            editor = new FavoritesEditor(favorites, local, here);
            stage = new Stage();
            input = new IsolatedInput(stage);
            stage.setTitle("Tessera UI test");
            stage.setScene(themes.install(new Scene(editor)));
            stage.show();
            editor.applyCss();
            editor.layout();
        });
    }

    private TabPane tabs() {
        return (TabPane) editor.lookup(".tab-pane");
    }

    private ListView<?> list(String id) {
        return (ListView<?>) editor.lookup("#favorites-" + id);
    }

    private void select(String id, int... indexes) throws Exception {
        run(() -> {
            list(id).getSelectionModel().clearSelection();
            for (int index : indexes) {
                list(id).getSelectionModel().select(index);
            }
        });
    }

    private void key(String id, KeyCode code, boolean alt) throws Exception {
        run(() -> input.send(list(id), new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, alt, false)));
    }

    private void press(String id) throws Exception {
        run(() -> {
            var button = (Button) editor.lookup("#favorites-" + id);
            assertFalse(button.isDisabled(), id);
            button.fire();
        });
    }

    private boolean disabled(String id) throws Exception {
        return Fx.call(() -> editor.lookup("#favorites-" + id).isDisabled());
    }

    private List<String> own() throws Exception {
        return Fx.call(() -> editor.toFavorites().own());
    }

    private void type(String text) throws Exception {
        run(() -> ((TextField) editor.lookup("#favorite-path")).setText(text));
    }

    private String path() throws Exception {
        return Fx.call(() -> ((TextField) editor.lookup("#favorite-path")).getText());
    }

    private String problem() throws Exception {
        return Fx.call(() -> ((Label) editor.lookup("#favorite-problem")).getText());
    }

    private static void run(Runnable action) throws Exception {
        Fx.call(() -> {
            action.run();
            return null;
        });
    }
}
