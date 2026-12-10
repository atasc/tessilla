package app.tessilla.ui;

import app.tessilla.plugin.PluginManager;
import app.tessilla.plugin.PluginSettings;
import app.tessilla.plugin.PluginStatus;
import app.tessilla.plugin.PluginStatus.State;
import app.tessilla.plugin.api.PluginApi;
import app.tessilla.settings.Theme;
import app.tessilla.testing.Fx;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static app.tessilla.testing.Fx.run;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginsPaneTest {

    @TempDir
    Path temporary;

    private final Themes themes = new Themes();
    private final List<String> questions = new ArrayList<>();
    private boolean answer = true;
    private Optional<Path> chosen = Optional.empty();
    private PluginsPane pane;
    private Stage stage;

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
    void showsThePluginsAndTurnsThemOffForTheNextStart() throws Exception {
        var settings = temporary.resolve("plugins.json");
        var folder = temporary.resolve("plugins");
        var notes = jar(folder.resolve("notes.jar"), "notes", "Note");
        var assistant = new PluginStatus("assistant", "Claude", "1.0.0", true, temporary.resolve("app.jar"),
                State.ACTIVE, "");
        var installed = new PluginStatus("notes", "Note", "1.0.0", false, notes, State.ACTIVE, "");
        var broken = new PluginStatus("broken.jar", "broken.jar", "", false, folder.resolve("broken.jar"),
                State.INVALID, "Manca il file META-INF/tessilla-plugin.properties");
        open(List.of(assistant, installed, broken), new PluginManager(settings, folder,
                List.of(assistant, installed, broken)));
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> themes.set(theme));
            Fx.save(Fx.snapshot(pane), "plugins-pane-" + theme);
        }

        assertEquals("In esecuzione", text("plugin-state-assistant"));
        assertTrue(text("plugin-problem-broken_jar").contains("tessilla-plugin.properties"));
        // A plugin without a valid descriptor cannot be turned off, and only installed JARs can be removed.
        assertNull(find("plugin-enabled-broken_jar"));
        assertNull(find("plugin-remove-assistant"));
        assertTrue(find("plugin-remove-notes") instanceof Button);
        assertEquals("", text("plugins-status"));

        run(() -> ((CheckBox) find("plugin-enabled-assistant")).fire());
        assertEquals(Set.of("assistant"), PluginSettings.load(settings).disabled());
        assertTrue(text("plugins-status").contains("prossimo avvio"), text("plugins-status"));
        // The list shows the state of this start: the change comes with the next one.
        assertEquals("In esecuzione", text("plugin-state-assistant"));
        run(() -> ((CheckBox) find("plugin-enabled-assistant")).fire());
        assertEquals(Set.of(), PluginSettings.load(settings).disabled());

        answer = false;
        run(() -> ((Button) find("plugin-remove-notes")).fire());
        assertEquals(List.of("Rimuovere il plugin Note?"), questions);
        assertTrue(Files.exists(notes));
        answer = true;
        run(() -> ((Button) find("plugin-remove-notes")).fire());
        assertFalse(Files.exists(notes));
        assertNull(find("plugin-remove-notes"));
        assertNull(find("plugin-enabled-notes"));
        assertTrue(text("plugin-state-notes").startsWith("Rimosso"), text("plugin-state-notes"));
    }

    @Test
    void installsAJarAfterAskingAndRefusesOneThatCannotRun() throws Exception {
        var settings = temporary.resolve("plugins.json");
        var folder = temporary.resolve("plugins");
        var assistant = new PluginStatus("assistant", "Claude", "1.0.0", true, temporary.resolve("app.jar"),
                State.ACTIVE, "");
        var manager = new PluginManager(settings, folder, List.of(assistant));
        // Installed again after it was turned off: it comes back on.
        manager.setEnabled("notes", false);
        open(List.of(assistant), manager);

        chosen = Optional.of(jar(temporary.resolve("downloads/assistant.jar"), "assistant", "Altro Claude"));
        click("plugins-install");
        assertTrue(questions.isEmpty());
        assertTrue(text("plugins-error").contains("fa già parte di Tessilla"), text("plugins-error"));

        chosen = Optional.of(jar(temporary.resolve("downloads/notes-1.2.jar"), "notes", "Note"));
        answer = false;
        click("plugins-install");
        assertEquals(1, questions.size());
        assertTrue(questions.getFirst().contains("Note 1.0.0 (id notes)"), questions.getFirst());
        assertTrue(questions.getFirst().contains("stessi permessi"), questions.getFirst());
        assertEquals("", text("plugins-error"));
        assertFalse(Files.exists(folder.resolve("notes.jar")));

        answer = true;
        click("plugins-install");
        assertTrue(Files.exists(folder.resolve("notes.jar")));
        assertTrue(text("plugins-status").contains("Note è installato"), text("plugins-status"));
        assertEquals(Set.of(), PluginSettings.load(settings).disabled());

        click("plugins-install");
        assertTrue(questions.getLast().contains("al posto della versione già installata"), questions.getLast());
    }

    @Test
    void withoutTheListOfDisabledPluginsNothingCanChange() throws Exception {
        var assistant = new PluginStatus("assistant", "Claude", "1.0.0", true, temporary.resolve("app.jar"),
                State.SAFE_MODE, "");
        open(List.of(assistant), null);
        assertNull(find("plugin-enabled-assistant"));
        assertTrue(Fx.call(() -> find("plugins-install").isDisabled()));
        assertFalse(text("plugins-error").isEmpty());
        assertTrue(Fx.call(() -> pane.lookupAll(".message-warning").stream()
                .anyMatch(node -> ((Label) node).getText().contains("modalità provvisoria"))));
    }

    private void open(List<PluginStatus> plugins, PluginManager manager) throws Exception {
        run(() -> {
            pane = new PluginsPane(plugins, manager, () -> chosen, (question, action) -> {
                questions.add(question);
                return answer;
            });
            stage = new Stage();
            stage.setTitle("Tessilla UI test");
            stage.setScene(themes.install(new Scene(pane, 620, 660)));
            stage.show();
        });
    }

    private void click(String id) throws Exception {
        run(() -> ((Button) find(id)).fire());
    }

    private Node find(String id) {
        return pane.lookup("#" + id);
    }

    private String text(String id) throws Exception {
        return Fx.call(() -> ((Label) find(id)).getText());
    }

    /** A plugin with only its descriptor, which is enough to install it. */
    private static Path jar(Path jar, String id, String name) throws IOException {
        Files.createDirectories(jar.getParent());
        try (var output = new JarOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new JarEntry(PluginApi.DESCRIPTOR));
            output.write(("id=" + id + "\nname=" + name + "\nversion=1.0.0\napi=" + PluginApi.VERSION
                    + "\nclass=demo.Plugin\n").getBytes(UTF_8));
        }
        return jar;
    }
}
