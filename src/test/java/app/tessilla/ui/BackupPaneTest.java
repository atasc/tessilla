package app.tessilla.ui;

import app.tessilla.backup.BackupService;
import app.tessilla.backup.TestData;
import app.tessilla.profile.HostProfile;
import app.tessilla.settings.Settings;
import app.tessilla.settings.Theme;
import app.tessilla.ssh.AuthMethod;
import app.tessilla.sync.SyncSettings;
import app.tessilla.testing.Fx;
import app.tessilla.testing.IsolatedInput;
import app.tessilla.vault.Credential.PasswordCredential;
import app.tessilla.vault.Secret;
import app.tessilla.vault.TestVaults;
import app.tessilla.vault.Vault;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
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
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;

import static app.tessilla.testing.Fx.get;
import static app.tessilla.testing.Fx.run;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(40)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class BackupPaneTest {

    private static final String PASSWORD = "password-principale";
    private static final UUID CLOUD = UUID.randomUUID();

    @TempDir
    Path directory;

    private final Themes themes = new Themes();
    private Path file;
    private Vault vault;
    private TestData data;
    private BackupPane pane;
    private Stage stage;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        file = directory.resolve("prova.tessilla-backup");
        var from = new TestData(directory.resolve("from"));
        from.apply(new Settings("", 20, 7, false, Theme.DARK, Settings.defaultShortcuts()));
        from.hosts().save(new HostProfile(UUID.randomUUID(), "web", "", "web.test", 22, "anna", AuthMethod.AUTO, "",
                null, null));
        var fromVault = TestVaults.at(directory.resolve("from/vault.json"));
        fromVault.create(PASSWORD);
        fromVault.save(new PasswordCredential(CLOUD, "web", "anna", new Secret("segreta")));
        from.applySync(new SyncSettings(true, "https://dav.example.test", "/Tessilla", CLOUD, 60));
        new BackupService(from, fromVault).create(new BackupService.Parts(true, true, true, true)).save(file);

        vault = TestVaults.at(directory.resolve("to/vault.json"));
        data = new TestData(directory.resolve("to"));
        run(() -> {
            pane = new BackupPane(new BackupService(data, vault), vault,
                    name -> Optional.of(directory.resolve(name)), () -> Optional.of(file));
            stage = new Stage();
            new IsolatedInput(stage);
            stage.setTitle("Tessilla UI test");
            stage.setScene(themes.install(new Scene(pane, 620, 620)));
            stage.show();
        });
    }

    @AfterEach
    void close() throws Exception {
        run(() -> {
            pane.close();
            stage.close();
        });
    }

    @Test
    void importsEverythingAfterTheRightPassword() throws Exception {
        press("import-button");
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> themes.set(theme));
            Fx.save(Fx.snapshot(pane), "backup-import-" + theme);
        }
        assertTrue(text("import-vault-note").contains("Verrà creato"));
        assertTrue(get(() -> choice("import-sync").isSelected() && !choice("import-sync").isDisable()));

        type("password-sbagliata");
        press("import-start");
        await(() -> text("backup-error").contains("Password errata"));
        assertTrue(text("backup-error").startsWith("Non è stato importato nulla"));
        assertEquals("", get(() -> ((PasswordField) pane.lookup("#import-password")).getText()));
        assertEquals(Vault.State.MISSING, vault.state());
        assertEquals(List.of(), data.hosts().hosts());
        assertEquals(Settings.DEFAULT, data.settings());
        assertEquals(Optional.empty(), data.sync());

        type(PASSWORD);
        press("import-start");
        await(() -> text("backup-notice").startsWith("Importazione completata"));
        assertEquals("Importazione completata (credenziali: 1, host: 1, preferenze, sincronizzazione cloud)",
                text("backup-notice"));
        assertEquals(CLOUD, data.sync().orElseThrow().credential());
        assertEquals(1, vault.credentials().orElseThrow().size());
        assertEquals(1, data.hosts().hosts().size());
        assertEquals(1, data.hostChanges);
        assertEquals(20, data.settings().fontSize());
    }

    @Test
    void followsTheStateOfTheVault() throws Exception {
        assertTrue(get(() -> choice("export-credentials").isDisable()));
        vault.create(PASSWORD);
        await(() -> !choice("export-credentials").isDisable());
        vault.lock();
        press("import-button");
        assertTrue(get(() -> choice("import-credentials").isDisable()));
        assertTrue(get(() -> pane.lookup("#import-password").isDisabled()));
        assertTrue(text("import-vault-note").contains("sblocca il vault"));
        vault.unlock(PASSWORD);
        await(() -> !choice("import-credentials").isDisable());
        assertFalse(get(() -> pane.lookup("#import-password").isDisabled()));
        vault.lock();
        await(() -> choice("import-credentials").isDisable());

        // The rest needs no password.
        press("import-start");
        assertEquals("Importazione completata (host: 1, preferenze, sincronizzazione cloud)", text("backup-notice"));
        assertEquals(Vault.State.LOCKED, vault.state());
    }

    @Test
    void exportsTheChosenPartsAndExplainsProblems() throws Exception {
        // Nothing is synchronized here.
        assertTrue(get(() -> choice("export-sync").isDisable()));
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> themes.set(theme));
            Fx.save(Fx.snapshot(pane), "backup-start-" + theme);
        }
        run(() -> {
            choice("export-settings").setSelected(false);
            choice("export-hosts").setSelected(false);
        });
        press("export-button");
        assertTrue(text("backup-error").contains("almeno una cosa"), text("backup-error"));
        run(() -> choice("export-hosts").setSelected(true));
        press("export-button");
        assertEquals("", text("backup-error"));
        assertTrue(text("backup-notice").startsWith("Backup salvato"));
        Fx.save(Fx.snapshot(pane), "backup-saved");
        try (var files = Files.list(directory)) {
            assertEquals(2, files.filter(path -> path.toString().endsWith(".tessilla-backup")).count());
        }

        Files.writeString(file, "altro");
        press("import-button");
        assertTrue(text("backup-error").contains("non è un backup"), text("backup-error"));
        assertEquals("", text("backup-notice"));
        Fx.save(Fx.snapshot(pane), "backup-error");
    }

    private CheckBox choice(String id) {
        return (CheckBox) pane.lookup("#" + id);
    }

    private void type(String text) throws Exception {
        run(() -> ((PasswordField) pane.lookup("#import-password")).setText(text));
    }

    /** The content of a scroll pane can be found only after its skin is created. */
    private void press(String id) throws Exception {
        run(() -> {
            var button = (Button) pane.lookup("#" + id);
            assertFalse(button.isDisabled(), id);
            button.fire();
            pane.applyCss();
            pane.layout();
        });
    }

    private String text(String id) {
        return get(() -> ((Label) pane.lookup("#" + id)).getText());
    }

    private void await(Callable<Boolean> condition) throws Exception {
        assertTrue(Fx.waitUntil(() -> {
            try {
                return condition.call();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, 10_000), () -> "error: " + text("backup-error"));
    }
}
