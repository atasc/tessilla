package app.tessilla.ui;

import app.tessilla.settings.Settings;
import app.tessilla.settings.SettingsStore;
import app.tessilla.settings.Theme;
import app.tessilla.sync.CloudSync;
import app.tessilla.sync.CloudSync.State;
import app.tessilla.sync.SyncSettings;
import app.tessilla.sync.SyncStore;
import app.tessilla.testing.Fx;
import app.tessilla.testing.IsolatedInput;
import app.tessilla.testing.WebDavServer;
import app.tessilla.vault.Credential.KeyCredential;
import app.tessilla.vault.Credential.PasswordCredential;
import app.tessilla.vault.Secret;
import app.tessilla.vault.TestVaults;
import app.tessilla.vault.Vault;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static app.tessilla.testing.Fx.run;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class CloudPaneTest {

    private static final String MASTER = "password-principale";
    private static final String FILE = "/Applications/Tessilla/" + SyncSettings.FILE_NAME;

    @TempDir
    Path directory;

    private final List<String> questions = new ArrayList<>();
    private final Themes themes = new Themes();
    private Settings settings = Settings.DEFAULT;
    private boolean answer = true;
    /** What the dialog of the master password would get: null when the user gives up. */
    private String typedMaster;
    private int unlockQuestions;
    private WebDavServer server;
    private Vault vault;
    private CloudSync sync;
    private CloudPane pane;
    private Stage stage;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        server = new WebDavServer("anna", "segreta");
        vault = TestVaults.at(directory.resolve("vault.json"));
        vault.create(MASTER);
        vault.save(new PasswordCredential(UUID.randomUUID(), "cloud", "anna", new Secret("segreta")));
        vault.save(new KeyCredential(UUID.randomUUID(), "chiave", "anna", "~/.ssh/id", new Secret("")));
        run(() -> {
            sync = new CloudSync(new SyncStore(directory.resolve("sync.json"), directory.resolve("state.json")),
                    vault, new CloudSync.Data() {
                @Override
                public Settings settings() {
                    return settings;
                }

                @Override
                public void apply(Settings changed) {
                    settings = changed;
                }

                @Override
                public boolean isEditing() {
                    return false;
                }
            }, Platform::runLater);
            stage = new Stage();
            new IsolatedInput(stage);
            stage.setTitle("Tessilla UI test");
            openPane();
            stage.show();
        });
    }

    private void openPane() {
        pane = new CloudPane(sync, vault, () -> { }, (question, action) -> {
            questions.add(action + ": " + question);
            return answer;
        }, () -> {
            unlockQuestions++;
            if (typedMaster != null) {
                try {
                    vault.unlock(typedMaster);
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
            return vault.state() == Vault.State.UNLOCKED;
        });
        stage.setScene(themes.install(new Scene(pane, 620, 660)));
    }

    @AfterEach
    void close() throws Exception {
        run(() -> {
            pane.close();
            sync.close();
            stage.close();
        });
        server.close();
    }

    @Test
    void savesSynchronizesAndResolvesConflicts() throws Exception {
        assertTrue(disabled("sync-now") && disabled("sync-remove"));
        assertEquals("/Applications/Tessilla", text("sync-folder"));
        write("sync-url", "http://webdav.test");
        press("sync-save");
        assertTrue(error().contains("https"), error());
        write("sync-url", server.url());
        press("sync-save");
        assertEquals("Scegli una credenziale con password", error());
        run(() -> {
            // Keys cannot be used here.
            assertEquals(1, credentials().getItems().size());
            credentials().getSelectionModel().selectFirst();
        });
        write("sync-interval", "ogni tanto");
        press("sync-save");
        assertTrue(error().contains("intero"), error());
        write("sync-interval", "90");
        run(() -> ((CheckBox) pane.lookup("#sync-enabled")).setSelected(true));
        press("sync-save");
        assertEquals("", error());
        assertEquals(90, Fx.call(() -> sync.config().orElseThrow().intervalSeconds()).intValue());
        assertFalse(visible("sync-keep-local") || visible("sync-use-remote"));

        press("sync-now");
        await(State.DONE);
        assertTrue(server.files.containsKey(FILE));
        assertEquals("Preferenze inviate al cloud", status());

        var here = new Settings("", 20, 15, true, Theme.DARK, Settings.defaultShortcuts());
        var there = new Settings("", 30, 15, true, Theme.LIGHT, Settings.defaultShortcuts());
        settings = here;
        server.files.put(FILE, SettingsStore.format(there));
        press("sync-now");
        await(State.CONFLICT);
        assertTrue(visible("sync-keep-local") && visible("sync-use-remote"));
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> themes.set(theme));
            Thread.sleep(300);
            Fx.save(Fx.snapshot(pane), "cloud-conflict-" + theme);
        }
        answer = false;
        press("sync-keep-local");
        press("sync-use-remote");
        assertEquals(2, questions.size());
        assertTrue(questions.getLast().contains("settings-before-sync.json"));
        assertEquals(here, settings);

        // The window can be closed and opened again.
        run(() -> {
            pane.close();
            openPane();
        });
        assertTrue(visible("sync-use-remote"));
        assertEquals("90", text("sync-interval"));
        assertEquals("cloud (anna)", credentialText());
        answer = true;
        press("sync-use-remote");
        await(State.DONE);
        assertEquals(there, settings);
        assertFalse(visible("sync-use-remote") || visible("sync-keep-local"));
    }

    @Test
    void followsTheVaultAndForgetsEverythingWhenRemoved() throws Exception {
        write("sync-url", server.url());
        run(() -> credentials().getSelectionModel().selectFirst());
        press("sync-save");
        assertEquals("", error());
        vault.lock();
        awaitCredential("Credenziale associata (vault bloccato)");
        press("sync-save");
        assertEquals("", error(), "the credential must be kept while the vault is locked");
        assertTrue(visible("sync-unlock"));

        // Sync now asks for the master password first; giving up synchronizes nothing.
        press("sync-now");
        assertEquals(1, unlockQuestions);
        assertEquals(Vault.State.LOCKED, vault.state());
        assertFalse(server.files.containsKey(FILE));

        typedMaster = MASTER;
        press("sync-unlock");
        assertEquals(2, unlockQuestions);
        awaitCredential("cloud (anna)");
        await(State.DONE);
        assertTrue(server.files.containsKey(FILE));
        assertTrue(Fx.waitUntil(() -> {
            try {
                return !visible("sync-unlock");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, 5_000));
        press("sync-now");
        assertEquals(2, unlockQuestions, "an unlocked vault needs no password");
        await(State.DONE);

        server.files.put(FILE, SettingsStore.format(Settings.DEFAULT));
        press("sync-remove");
        assertTrue(questions.getLast().startsWith("Rimuovi: "));
        assertEquals("", text("sync-url"));
        assertTrue(disabled("sync-now"));
        assertFalse(Files.exists(directory.resolve("sync.json")));
        assertTrue(server.files.containsKey(FILE));
        assertEquals(2, vault.credentials().orElseThrow().size());
    }

    @SuppressWarnings("unchecked")
    private ComboBox<Object> credentials() {
        return (ComboBox<Object>) pane.lookup("#sync-credential");
    }

    private String credentialText() throws Exception {
        return Fx.call(() -> credentials().getConverter().toString(credentials().getValue()));
    }

    private void awaitCredential(String expected) throws Exception {
        assertTrue(Fx.waitUntil(() -> {
            try {
                return credentialText().equals(expected);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, 15_000), credentialText());
    }

    private void await(State state) throws Exception {
        assertTrue(Fx.waitUntil(() -> {
            try {
                return Fx.call(() -> sync.status().state()) == state;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, 10_000), status());
    }

    private String status() throws Exception {
        return Fx.call(() -> ((Label) pane.lookup("#sync-status")).getText());
    }

    private String error() throws Exception {
        return Fx.call(() -> ((Label) pane.lookup("#sync-error")).getText());
    }

    private String text(String id) throws Exception {
        return Fx.call(() -> {
            pane.applyCss();
            return ((TextField) pane.lookup("#" + id)).getText();
        });
    }

    private void write(String id, String text) throws Exception {
        run(() -> {
            pane.applyCss();
            ((TextField) pane.lookup("#" + id)).setText(text);
        });
    }

    private boolean visible(String id) throws Exception {
        return Fx.call(() -> {
            pane.applyCss();
            return pane.lookup("#" + id).isVisible();
        });
    }

    private boolean disabled(String id) throws Exception {
        return Fx.call(() -> {
            pane.applyCss();
            return pane.lookup("#" + id).isDisabled();
        });
    }

    private void press(String id) throws Exception {
        run(() -> {
            pane.applyCss();
            ((Button) pane.lookup("#" + id)).fire();
        });
    }
}
