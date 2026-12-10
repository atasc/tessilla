package app.tessilla.ui;

import app.tessilla.profile.HostProfile;
import app.tessilla.ssh.AuthMethod;
import app.tessilla.settings.Theme;
import app.tessilla.testing.Fx;
import app.tessilla.testing.IsolatedInput;
import app.tessilla.vault.Credential;
import app.tessilla.vault.Credential.KeyCredential;
import app.tessilla.vault.Credential.PasswordCredential;
import app.tessilla.vault.FakeFingerprintReader;
import app.tessilla.vault.FingerprintReader.Result;
import app.tessilla.vault.QuickUnlock;
import app.tessilla.vault.TestVaults;
import app.tessilla.vault.Vault;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static app.tessilla.testing.Fx.get;
import static app.tessilla.testing.Fx.run;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(40)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class CredentialsPaneTest {

    private static final String PASSWORD = "password-principale";

    @TempDir
    Path directory;

    private List<HostProfile> users = List.of();
    private boolean answer = true;
    private Vault vault;
    private CredentialsPane pane;
    private final Themes themes = new Themes();
    private Stage stage;
    private String browsedFrom;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        vault = TestVaults.at(directory.resolve("vault.json"));
        run(() -> {
            pane = new CredentialsPane(vault, _ -> users, "anna",
                    current -> {
                        browsedFrom = current;
                        return Optional.of(Path.of("/tmp/chiave"));
                    }, _ -> answer);
            stage = new Stage();
            input = new IsolatedInput(stage);
            stage.setTitle("Tessilla UI test");
            stage.setScene(themes.install(new Scene(pane, 620, 520)));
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
    void createsLocksAndUnlocksTheVault() throws Exception {
        Fx.save(Fx.snapshot(pane), "vault-1-create");
        write("new-password", PASSWORD);
        write("repeat-password", "diversa");
        press("create-vault");
        assertEquals("Le due password sono diverse", error());
        write("new-password", "corta");
        write("repeat-password", "corta");
        press("create-vault");
        awaitError("almeno 10");
        write("new-password", PASSWORD);
        write("repeat-password", PASSWORD);
        var typed = field("new-password");
        press("create-vault");
        awaitNode("new-credential");
        assertEquals("", get(typed::getText), "the password must be forgotten");

        press("lock-vault");
        awaitNode("unlock-vault");
        write("master-password", "sbagliata");
        press("unlock-vault");
        awaitError("Password errata");
        assertEquals("", get(() -> field("master-password").getText()));
        Fx.save(Fx.snapshot(pane), "vault-2-unlock");
        write("master-password", PASSWORD);
        press("unlock-vault");
        awaitNode("new-credential");
    }

    @Test
    void aFingerUnlocksTheVaultOnlyWhenAsked() throws Exception {
        var reader = new FakeFingerprintReader();
        var quick = new QuickUnlock(vault, reader, null);
        usePane(quick);
        createVault();
        assertTrue(Fx.waitUntil(() -> get(() -> pane.lookup("#quick-unlock").isVisible()), 15_000));
        run(() -> ((CheckBox) pane.lookup("#quick-unlock")).setSelected(true));
        assertTrue(quick.isEnabled());
        Fx.save(Fx.snapshot(pane), "vault-quick-unlock");

        press("lock-vault");
        awaitNode("unlock-finger");
        // The reader stays free for other programs until the button is pressed.
        assertEquals(0, reader.verified.get());
        press("unlock-finger");
        assertTrue(Fx.waitUntil(() -> reader.waiting.get() == 1
                && "Appoggia il dito sul lettore".equals(get(() -> ((Label) pane.lookup("#finger-status")).getText())),
                15_000));
        assertTrue(get(() -> pane.lookup("#unlock-finger").isDisabled()));
        Fx.save(Fx.snapshot(pane), "vault-finger");
        reader.touch(Result.NO_MATCH);
        assertTrue(Fx.waitUntil(() -> "Impronta non riconosciuta: riprova"
                .equals(get(() -> ((Label) pane.lookup("#finger-status")).getText())), 15_000));
        reader.touch(Result.MATCH);
        awaitNode("new-credential");

        // Locked again, leaving the page stops the wait.
        press("lock-vault");
        press("unlock-finger");
        assertTrue(Fx.waitUntil(() -> reader.waiting.get() == 1, 15_000));
        write("master-password", PASSWORD);
        press("unlock-vault");
        awaitNode("new-credential");
        assertTrue(Fx.waitUntil(() -> reader.waiting.get() == 0, 15_000));

        // Without a reader the choice is not shown.
        reader.ready = false;
        quick.setEnabled(false);
        usePane(quick);
        Thread.sleep(300);
        assertFalse(get(() -> pane.lookup("#quick-unlock").isVisible()));
        press("lock-vault");
        awaitNode("unlock-vault");
        assertTrue(get(() -> pane.lookup("#unlock-finger") == null));
    }

    private void usePane(QuickUnlock quick) throws Exception {
        run(() -> {
            pane.close();
            pane = new CredentialsPane(vault, quick, _ -> users, "anna", _ -> Optional.empty(), _ -> answer);
            stage.getScene().setRoot(pane);
        });
    }

    @Test
    void duplicatesACredentialWithItsSecrets() throws Exception {
        createVault();
        vault.save(new KeyCredential(UUID.randomUUID(), "chiave", "root", "~/.ssh/chiave",
                new app.tessilla.vault.Secret("frase")));
        awaitList(1);
        assertTrue(get(() -> pane.lookup("#duplicate-credential").isDisabled()), "nothing is selected");
        select(0);
        press("duplicate-credential");
        assertEquals("chiave (copia)", get(() -> field("credential-name").getText()));
        assertEquals("", get(() -> field("credential-passphrase").getText()), "secrets are never shown");
        Fx.save(Fx.snapshot(pane), "vault-duplicate");
        // Cancelling saves nothing.
        press("cancel-credential");
        assertEquals(1, vault.credentials().orElseThrow().size());

        select(0);
        press("duplicate-credential");
        write("credential-user", "anna");
        press("save-credential");
        assertEquals("", error());
        var credentials = vault.credentials().orElseThrow();
        assertEquals(List.of("chiave", "chiave (copia)"), credentials.stream().map(Credential::name).toList());
        var original = (KeyCredential) credentials.get(0);
        var copy = (KeyCredential) credentials.get(1);
        assertFalse(original.id().equals(copy.id()));
        assertEquals("root", original.user());
        assertEquals("anna", copy.user());
        assertEquals("~/.ssh/chiave", copy.keyFile());
        assertEquals("frase", copy.passphrase().reveal(), "the copy keeps the passphrase");

        // A copy of the copy gets a number, not a second suffix.
        assertTrue(Fx.waitUntil(() -> get(() -> list().getItems().size()) == 2, 5_000));
        select(1);
        press("duplicate-credential");
        assertEquals("chiave (copia 2)", get(() -> field("credential-name").getText()));
    }

    @Test
    void aDoubleClickOnACredentialEditsIt() throws Exception {
        createVault();
        vault.addAll(List.of(new PasswordCredential(UUID.randomUUID(), "web", "anna",
                        new app.tessilla.vault.Secret("segreta")),
                new PasswordCredential(UUID.randomUUID(), "posta", "marco", new app.tessilla.vault.Secret("altra"))));
        awaitList(2);

        // Only a double click with the left button, on a credential.
        click(1, MouseButton.PRIMARY, 1);
        click(1, MouseButton.SECONDARY, 2);
        click(5, MouseButton.PRIMARY, 2);
        assertTrue(get(() -> pane.lookup("#credential-name") == null), "the editor opened too soon");

        // The list is in alphabetical order: the second row is "web".
        click(1, MouseButton.PRIMARY, 2);
        assertEquals("web", get(() -> field("credential-name").getText()));
        assertEquals("anna", get(() -> field("credential-user").getText()));
        press("cancel-credential");
        assertEquals(2, vault.credentials().orElseThrow().size());
    }

    /** Clicks the cell at a row of the list, which may be empty. */
    private void click(int row, MouseButton button, int count) throws Exception {
        run(() -> {
            pane.applyCss();
            pane.layout();
            var cell = list().lookupAll(".list-cell").stream()
                    .map(node -> (ListCell<?>) node)
                    .filter(candidate -> candidate.getIndex() == row)
                    .findFirst().orElseThrow(() -> new AssertionError("no cell at row " + row));
            input.send(cell, new MouseEvent(MouseEvent.MOUSE_CLICKED, 5, 5, 5, 5, button, count,
                    false, false, false, false, button == MouseButton.PRIMARY, false,
                    button == MouseButton.SECONDARY, true, false, true, null));
            pane.applyCss();
            pane.layout();
        });
    }

    private void awaitList(int size) throws Exception {
        assertTrue(Fx.waitUntil(() -> get(() -> list() != null && list().getItems().size() == size), 5_000));
    }

    @Test
    void editsCredentialsWithoutShowingSavedSecrets() throws Exception {
        createVault();
        press("new-credential");
        write("credential-name", "web");
        press("save-credential");
        assertEquals("Scrivi la password", error());
        write("credential-password", "segreta");
        press("save-credential");
        assertEquals("segreta", ((PasswordCredential) credential(0)).password().reveal());

        select(0);
        press("edit-credential");
        assertEquals("", get(() -> field("credential-password").getText()));
        write("credential-user", "marco");
        Fx.save(Fx.snapshot(pane), "vault-3-edit");
        press("save-credential");
        var changed = (PasswordCredential) credential(0);
        assertEquals("marco", changed.user());
        assertEquals("segreta", changed.password().reveal(), "an empty field keeps the password");

        press("new-credential");
        write("credential-name", "chiave");
        run(() -> this.<String>combo("credential-type").setValue("Chiave privata"));
        write("credential-key", "~/.ssh/chiave");
        press("save-credential");
        assertTrue(error().startsWith("Scrivi la passphrase"));
        write("credential-passphrase", "frase");
        press("save-credential");
        assertEquals("frase", ((KeyCredential) credential(0)).passphrase().reveal());
        Fx.save(Fx.snapshot(pane), "vault-4-list");

        select(0);
        press("edit-credential");
        press("save-credential");
        assertEquals("frase", ((KeyCredential) credential(0)).passphrase().reveal());
        press("edit-credential");
        run(() -> ((CheckBox) pane.lookup("#credential-no-passphrase")).setSelected(true));
        press("save-credential");
        assertTrue(((KeyCredential) credential(0)).passphrase().isEmpty());

        // Changing type must not reuse a secret of the other type.
        press("edit-credential");
        run(() -> this.<String>combo("credential-type").setValue("Password"));
        press("save-credential");
        assertEquals("Scrivi la password", error());
        press("cancel-credential");
        assertEquals("chiave", get(() -> ((Credential) list().getSelectionModel().getSelectedItem()).name()));
        assertEquals(2, vault.credentials().orElseThrow().size());
    }

    @Test
    void makesAKeyAndInstallsItOnAHost() throws Exception {
        var made = new java.util.ArrayList<String>();
        var installed = new java.util.ArrayList<String>();
        var used = new java.util.ArrayList<String>();
        var web = new HostProfile(UUID.randomUUID(), "web", "", "10.0.0.1", 22, "root", AuthMethod.AUTO, "",
                null, null);
        var db = new HostProfile(UUID.randomUUID(), "db", "", "10.0.0.2", 22, "anna", AuthMethod.AUTO, "",
                null, null);
        var tools = new CredentialsPane.KeyTools() {
            @Override
            public String suggestedFile() {
                return "/home/anna/.ssh/id_ed25519";
            }

            @Override
            public void generate(Path file, app.tessilla.vault.Secret passphrase) {
                made.add(file + " " + passphrase.reveal());
            }

            @Override
            public List<HostProfile> hosts() {
                return List.of(web, db);
            }

            @Override
            public boolean install(UUID host, KeyCredential key) {
                installed.add(host + " " + key.keyFile());
                return installed.size() == 1;
            }

            @Override
            public void use(UUID host, UUID credential) {
                used.add(host + " " + credential);
            }
        };
        run(() -> {
            pane.close();
            pane = new CredentialsPane(vault, null, _ -> users, "anna", _ -> Optional.empty(), _ -> answer, tools);
            stage.getScene().setRoot(pane);
        });
        visibleList = null;
        createVault();
        addPassword("web");
        select(0);
        assertTrue(get(() -> pane.lookup("#install-key").isDisabled()), "only keys can be installed");

        press("new-credential");
        write("credential-name", "chiave");
        run(() -> this.<String>combo("credential-type").setValue("Chiave privata"));
        press("generate-key");
        assertTrue(error().startsWith("Scrivi la passphrase della nuova chiave"), error());
        assertEquals("/home/anna/.ssh/id_ed25519", get(() -> field("credential-key").getText()));
        write("credential-passphrase", "frase");
        press("generate-key");
        assertTrue(Fx.waitUntil(() -> notice().contains("id_ed25519.pub"), 10_000), notice());
        assertEquals(List.of("/home/anna/.ssh/id_ed25519 frase"), made);
        Fx.save(Fx.snapshot(pane), "vault-key-generated");
        press("save-credential");
        awaitNode("new-credential");
        var key = (KeyCredential) vault.credentials().orElseThrow().stream()
                .filter(item -> item.name().equals("chiave")).findFirst().orElseThrow();
        assertEquals("anna", key.user());

        run(() -> list().getSelectionModel().select(list().getItems().indexOf(key)));
        press("install-key");
        awaitNode("install-host");
        assertTrue(get(() -> pane.lookup("#confirm-install").isDisabled()), "a host must be chosen");
        run(() -> this.<HostProfile>combo("install-host").setValue(web));
        Fx.save(Fx.snapshot(pane), "vault-key-install");
        press("confirm-install");
        // The credential is anna, the host root: the key would go to another user.
        assertTrue(error().contains("root"), error());
        assertEquals(List.of(), installed);

        run(() -> ((CheckBox) pane.lookup("#install-use")).setSelected(false));
        press("confirm-install");
        awaitNode("new-credential");
        assertTrue(Fx.waitUntil(() -> notice().contains("installata per root@web"), 10_000), notice());
        assertEquals(List.of(web.id() + " /home/anna/.ssh/id_ed25519"), installed);
        assertEquals(List.of(), used);
        assertEquals(key.id(), get(() -> ((Credential) list().getSelectionModel().getSelectedItem()).id()));

        press("install-key");
        awaitNode("install-host");
        run(() -> this.<HostProfile>combo("install-host").setValue(db));
        press("confirm-install");
        awaitNode("new-credential");
        assertTrue(Fx.waitUntil(() -> notice().contains("era già"), 10_000), notice());
        assertTrue(notice().contains("db adesso usa questa credenziale"), notice());
        assertEquals(List.of(db.id() + " " + key.id()), used);
    }

    private String notice() {
        return get(() -> ((Label) pane.lookup("#credential-notice")).getText());
    }

    @Test
    void rowsDoNotOverlapWhenTheTypeChanges() throws Exception {
        createVault();
        press("new-credential");
        for (var type : List.of("Password", "Chiave privata", "Password", "Chiave privata")) {
            run(() -> {
                this.<String>combo("credential-type").setValue(type);
                pane.applyCss();
                pane.layout();
                var nodes = field("credential-name").getParent().getChildrenUnmodifiable().stream()
                        .filter(Node::isVisible).toList();
                assertEquals(type.equals("Password") ? 8 : 12, nodes.size(), type);
                assertEquals(2, nodes.stream().map(node -> Math.round(node.getLayoutX()))
                        .distinct().count(), type + ": labels and fields must be in two columns");
                for (var node : nodes) {
                    for (var other : nodes) {
                        assertTrue(node == other || !node.getLayoutBounds().isEmpty()
                                        && !node.getBoundsInParent().intersects(other.getBoundsInParent()),
                                type + ": " + node + " overlaps " + other);
                    }
                }
            });
        }

        // The key can be chosen whether or not it has a passphrase.
        assertFalse(get(() -> ((CheckBox) pane.lookup("#credential-no-passphrase")).isSelected()));
        write("credential-key", "~/chiavi/server.pem");
        run(() -> field("credential-key").getParent().getChildrenUnmodifiable().stream()
                .filter(Button.class::isInstance).map(Button.class::cast).findFirst().orElseThrow().fire());
        assertEquals("/tmp/chiave", get(() -> field("credential-key").getText()));
        assertEquals("~/chiavi/server.pem", browsedFrom);
        Fx.save(Fx.snapshot(pane), "vault-6-key");
        run(() -> themes.set(Theme.DARK));
        Thread.sleep(300);
        Fx.save(Fx.snapshot(pane), "vault-6-key-DARK");
    }

    @Test
    void protectsCredentialsInUse() throws Exception {
        createVault();
        addPassword("web");
        users = List.of(new HostProfile(UUID.randomUUID(), "server-web", "", "web.test", 22, "",
                AuthMethod.AUTO, "", null, credential(0).id()));
        select(0);
        press("delete-credential");
        assertTrue(error().contains("server-web"));
        users = List.of();
        answer = false;
        press("delete-credential");
        assertEquals(1, vault.credentials().orElseThrow().size());
        answer = true;
        press("delete-credential");
        assertTrue(vault.credentials().orElseThrow().isEmpty());
        assertTrue(Fx.waitUntil(() -> get(() -> list().getItems().isEmpty()), 15_000));
    }

    @Test
    void lockingElsewhereClosesTheFormAndForgetsItsText() throws Exception {
        createVault();
        addPassword("web");
        press("new-credential");
        write("credential-password", "non salvata");
        var field = field("credential-password");
        vault.lock();
        awaitNode("unlock-vault");
        assertEquals("", get(field::getText));
        assertTrue(get(() -> list().getItems().isEmpty()), "the list must not keep the credentials");

        vault.unlock(PASSWORD);
        awaitNode("new-credential");
        assertEquals(1, get(() -> list().getItems().size()));
    }

    @Test
    void changesTheMasterPassword() throws Exception {
        createVault();
        addPassword("web");
        press("change-password");
        write("current-password", "sbagliata!!");
        write("new-password", "nuova-password");
        write("repeat-password", "nuova-password");
        press("confirm-password");
        awaitError("password attuale non è corretta");
        write("current-password", PASSWORD);
        press("confirm-password");
        awaitNode("new-credential");
        vault.lock();
        awaitNode("unlock-vault");
        vault.unlock("nuova-password");
        assertEquals(1, vault.credentials().orElseThrow().size());
    }

    @Test
    void hostEditorFollowsTheVault() throws Exception {
        createVault();
        addPassword("web");
        var saved = credential(0);
        var host = new HostProfile(UUID.randomUUID(), "web", "", "web.test", 22, "", AuthMethod.AUTO, "",
                null, saved.id());
        vault.lock();
        var editor = get(() -> new HostEditor(host, List.of(host), "anna", _ -> Optional.empty(),
                vault::credentials, () -> { }, List.of()));
        run(() -> stage.setScene(themes.install(new Scene(editor, 620, 520))));
        var combo = get(() -> (ComboBox<?>) editor.lookup("#host-credential"));
        assertEquals("Credenziale associata (vault bloccato)", label(combo));
        assertTrue(get(() -> editor.lookup("#host-user").isDisabled()));
        assertEquals(saved.id(), get(editor::toProfile).credential(), "a locked vault must not change the host");

        vault.unlock(PASSWORD);
        run(() -> combo.getOnShowing().handle(null));
        assertEquals("web (anna)", label(combo));
        Fx.save(Fx.snapshot(editor), "vault-5-host");
        vault.delete(saved.id());
        run(() -> combo.getOnShowing().handle(null));
        assertEquals("Credenziale eliminata", label(combo));
        run(() -> combo.getSelectionModel().selectFirst());
        assertFalse(get(() -> editor.lookup("#host-user").isDisabled()));
        assertEquals(null, get(() -> {
            ((TextField) editor.lookup("#host-user")).setText("anna");
            return editor.toProfile();
        }).credential());
    }

    private static <T> String label(ComboBox<T> combo) {
        return get(() -> combo.getConverter().toString(combo.getValue()));
    }

    private void createVault() throws Exception {
        vault.create(PASSWORD);
        awaitNode("new-credential");
    }

    private void addPassword(String name) throws Exception {
        press("new-credential");
        write("credential-name", name);
        write("credential-password", "segreta");
        press("save-credential");
        assertEquals("", error());
        assertTrue(Fx.waitUntil(() -> get(() -> list() != null && list().getItems().size() == 1), 15_000));
    }

    private Credential credential(int index) {
        return vault.credentials().orElseThrow().get(index);
    }

    private void select(int index) throws Exception {
        run(() -> list().getSelectionModel().select(index));
    }

    private void press(String id) throws Exception {
        run(() -> {
            pane.applyCss();
            pane.layout();
            var button = (Button) pane.lookup("#" + id);
            assertFalse(button.isDisabled(), id);
            button.fire();
            pane.applyCss();
            pane.layout();
        });
    }

    private void write(String id, String text) throws Exception {
        run(() -> field(id).setText(text));
    }

    private TextField field(String id) {
        return (TextField) pane.lookup("#" + id);
    }

    @SuppressWarnings("unchecked")
    private <T> ComboBox<T> combo(String id) {
        return (ComboBox<T>) pane.lookup("#" + id);
    }

    private ListView<?> visibleList;
    private IsolatedInput input;

    /** The list is the same object even when another page is shown. */
    private ListView<?> list() {
        if (visibleList == null) {
            visibleList = (ListView<?>) pane.lookup("#credential-list");
        }
        return visibleList;
    }

    private void awaitNode(String id) throws Exception {
        assertTrue(Fx.waitUntil(() -> get(() -> {
            var node = pane.lookup("#" + id);
            return node != null && !node.isDisabled();
        }), 10_000), "missing " + id + ", error: " + error());
    }

    private void awaitError(String text) throws Exception {
        assertTrue(Fx.waitUntil(() -> error().contains(text) && get(() -> !pane.getCenter().isDisabled()), 10_000),
                error());
    }

    private String error() {
        return get(() -> ((Label) pane.lookup("#credential-error")).getText());
    }
}
