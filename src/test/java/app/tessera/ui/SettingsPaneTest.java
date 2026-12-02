package app.tessera.ui;

import app.tessera.settings.ColorSettings;
import app.tessera.settings.Command;
import app.tessera.settings.Settings;
import app.tessera.settings.Shortcut;
import app.tessera.settings.Theme;
import app.tessera.terminal.Appearance;
import app.tessera.testing.Fx;
import app.tessera.testing.IsolatedInput;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class SettingsPaneTest {

    private Settings saved;
    private boolean fail;
    private boolean closed;
    private SettingsPane pane;
    private Stage stage;
    private IsolatedInput input;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        run(() -> {
            pane = new SettingsPane(Settings.DEFAULT, List.of("DejaVu Sans Mono"), settings -> {
                if (fail) {
                    throw new IOException("disco pieno");
                }
                saved = settings;
            }, () -> closed = true);
            stage = new Stage();
            input = new IsolatedInput(stage);
            stage.setTitle("Tessera UI test");
            stage.setScene(new Themes().install(new Scene(pane, 620, 620)));
            stage.show();
        });
    }

    @AfterEach
    void close() throws Exception {
        run(stage::close);
    }

    @Test
    void changesHowManyFilesAreCopiedTogether() throws Exception {
        var transfers = Fx.call(() -> (TextField) pane.lookup("#settings-transfers"));
        assertEquals("6", Fx.call(transfers::getText));
        for (var wrong : List.of("", "due", "0", "9")) {
            run(() -> transfers.setText(wrong));
            run(() -> ((Button) pane.lookup("#save-settings")).fire());
            assertFalse(Fx.call(() -> ((Label) pane.lookup("#settings-error")).getText().isEmpty()), wrong);
        }
        run(() -> pane.load(Settings.DEFAULT.withTransfers(3)));
        assertEquals("3", Fx.call(transfers::getText));
        assertFalse(Fx.call(pane::isEditing));
        run(() -> transfers.setText(" 2 "));
        assertTrue(Fx.call(pane::isEditing));
        run(() -> ((Button) pane.lookup("#save-settings")).fire());
        assertEquals("", Fx.call(() -> ((Label) pane.lookup("#settings-error")).getText()));
        assertFalse(Fx.call(pane::isEditing));
    }

    @Test
    void choosesWhetherToConfirmClosing() throws Exception {
        var confirm = Fx.call(() -> (CheckBox) pane.lookup("#settings-confirm-close"));
        assertTrue(Fx.call(confirm::isSelected));
        run(() -> confirm.setSelected(false));
        assertTrue(Fx.call(pane::isEditing));
        click("save-settings");
        assertFalse(saved.confirmClose());
        assertFalse(Fx.call(pane::isEditing));
        run(() -> pane.load(Settings.DEFAULT));
        assertTrue(Fx.call(confirm::isSelected));
    }

    /** Otherwise the synchronization could replace what the user is writing. */
    @Test
    void knowsWhetherThereAreUnsavedChanges() throws Exception {
        var size = Fx.call(() -> (TextField) pane.lookup("#settings-font-size"));
        assertFalse(Fx.call(pane::isEditing));
        for (var text : List.of("20", "")) {
            run(() -> size.setText(text));
            assertTrue(Fx.call(pane::isEditing), text);
        }
        run(() -> size.setText("14"));
        assertFalse(Fx.call(pane::isEditing));
        run(() -> size.setText("20"));
        run(() -> ((Button) pane.lookup("#default-settings")).fire());
        assertFalse(Fx.call(pane::isEditing));
        // The colors are in another tab.
        var colors = ColorSettings.DEFAULT.withPalette(true, true);
        var other = new Settings("", 22, 15, true, Theme.DARK, Settings.defaultShortcuts()).withColors(colors);
        run(() -> pane.load(other));
        assertFalse(Fx.call(pane::isEditing));
        run(() -> ((Button) pane.lookup("#default-settings")).fire());
        assertTrue(Fx.call(pane::isEditing), "the default values are not saved yet");
        run(() -> ((Button) pane.lookup("#save-settings")).fire());
        assertFalse(Fx.call(pane::isEditing));
    }

    @Test
    void changesShortcutsByPressingThem() throws Exception {
        Fx.save(Fx.snapshot(pane), "settings");
        press(Command.NEW_TAB, KeyCode.C, true, false, false);
        assertTrue(error().contains("shell"), error());
        assertEquals("Ctrl+Shift+T", field(Command.NEW_TAB).getText());

        press(Command.NEW_TAB, KeyCode.W, true, true, false);
        assertEquals("", error());
        click("save-settings");
        assertTrue(error().contains("Chiudi pannello"), error());
        assertNull(saved);
        assertFalse(closed);

        press(Command.CLOSE_PANE, KeyCode.DELETE, false, false, false);
        press(Command.HOSTS, KeyCode.F2, false, false, true);
        click("save-settings");
        assertEquals("", error());
        assertTrue(closed);
        assertEquals(Shortcut.parse("Ctrl+Shift+W"), saved.shortcuts().get(Command.NEW_TAB));
        assertFalse(saved.shortcuts().containsKey(Command.CLOSE_PANE));
        assertEquals(Shortcut.parse("Alt+F2"), saved.shortcuts().get(Command.HOSTS));

        click("default-settings");
        click("save-settings");
        assertEquals(Settings.DEFAULT, saved);
    }

    @Test
    @SuppressWarnings("unchecked")
    void choosesTheTheme() throws Exception {
        var theme = (ComboBox<Theme>) get(() -> pane.lookup("#settings-theme"));
        assertEquals(List.of(Theme.values()), get(() -> List.copyOf(theme.getItems())));
        assertEquals(Theme.SYSTEM, get(theme::getValue));
        assertEquals("Scuro", get(() -> theme.getConverter().toString(Theme.DARK)));
        run(() -> theme.setValue(Theme.DARK));
        assertNull(saved);
        click("save-settings");
        assertEquals(Theme.DARK, saved.theme());
    }

    @Test
    void showsTheVersionOfTheBuild() {
        assertEquals("Tessera " + System.getProperty("tessera.expectedVersion"),
                get(() -> ((Label) pane.lookup("#app-version")).getText()));
    }

    @Test
    void explainsInvalidNumbersAndFailedSaves() throws Exception {
        run(() -> ((TextField) pane.lookup("#settings-font-size")).setText("grande"));
        click("save-settings");
        assertTrue(error().contains("numero intero"));
        run(() -> ((TextField) pane.lookup("#settings-font-size")).setText("200"));
        click("save-settings");
        assertTrue(error().contains("tra 8 e 40"));
        run(() -> ((TextField) pane.lookup("#settings-font-size")).setText("18"));
        fail = true;
        click("save-settings");
        assertTrue(error().contains("disco pieno"));
        assertFalse(closed);
    }

    @Test
    void findsOnlyFixedWidthFonts() throws Exception {
        long start = System.nanoTime();
        var fonts = Fx.call(Appearance::fixedWidthFonts);
        System.out.println("fixed-width fonts: " + fonts + " in " + (System.nanoTime() - start) / 1_000_000 + " ms");
        assertTrue(fonts.contains("DejaVu Sans Mono"), fonts.toString());
        assertFalse(fonts.contains("DejaVu Sans"), fonts.toString());
        assertEquals("DejaVu Sans Mono",
                Appearance.of("DejaVu Sans Mono", 18, ColorSettings.DEFAULT).font().getFamily());
        assertEquals(Appearance.defaults().font(), Appearance.of("non installato", 14, ColorSettings.DEFAULT).font());
    }

    private void press(Command command, KeyCode key, boolean ctrl, boolean shift, boolean alt) throws Exception {
        run(() -> input.send(field(command),
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", key, shift, ctrl, alt, false)));
    }

    private TextField field(Command command) {
        return (TextField) pane.lookup("#shortcut-" + command.name());
    }

    private void click(String id) throws Exception {
        run(() -> ((Button) pane.lookup("#" + id)).fire());
    }

    private String error() {
        return get(() -> ((Label) pane.lookup("#settings-error")).getText());
    }

    private static void run(Runnable action) throws Exception {
        Fx.call(() -> {
            action.run();
            return null;
        });
    }

    private static <T> T get(Callable<T> action) {
        try {
            return Fx.call(action);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
