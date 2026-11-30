package app.tessera.ui;

import app.tessera.profile.HostProfile;
import app.tessera.profile.ProfileStore;
import app.tessera.ssh.AuthMethod;
import app.tessera.ssh.SshHost;
import app.tessera.settings.Theme;
import app.tessera.testing.Contrast;
import app.tessera.testing.Fx;
import app.tessera.testing.IsolatedInput;
import app.tessera.testing.Menus;
import app.tessera.vault.Credential;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class HostsPaneTest {

    @TempDir
    Path directory;

    private final List<HostProfile> opened = new ArrayList<>();
    private final List<SshHost> quick = new ArrayList<>();
    private Optional<List<Credential>> credentials = Optional.empty();
    private boolean answer = true;
    private ProfileStore store;
    private HostsPane pane;
    private final Themes themes = new Themes();
    private Stage stage;
    private IsolatedInput input;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        store = ProfileStore.open(directory.resolve("profiles.json"));
        run(() -> {
            pane = new HostsPane(store, "anna", () -> Optional.of(Path.of("/tmp/chiave")),
                    () -> credentials, () -> { }, _ -> answer,
                    opened::add, quick::add);
            stage = new Stage();
            input = new IsolatedInput(stage);
            stage.setTitle("Tessera UI test");
            stage.setScene(themes.install(new Scene(pane, 620, 560)));
            stage.show();
        });
    }

    @AfterEach
    void close() throws Exception {
        run(stage::close);
    }

    @Test
    void isReadableInBothThemes() throws Exception {
        var search = field("host-search");
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> {
                themes.set(theme);
                // Outside of tests, the next frame does this.
                pane.applyCss();
            });
            Menus.assertReadable(() -> Menus.request(input, search), theme, "menu-text-field");
            Fx.save(Fx.snapshot(pane), "hosts-list-" + theme);
            press("new-button");
            Fx.save(Fx.snapshot(pane), "hosts-editor-" + theme);
            press("cancel-button");
        }
    }

    @Test
    void dialogsUseTheChosenTheme() throws Exception {
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> {
                themes.set(theme);
                var alert = new Alert(Alert.AlertType.CONFIRMATION, "Eliminare l'host?");
                alert.initOwner(stage);
                var dialog = alert.getDialogPane();
                themes.install(dialog.getScene());
                dialog.applyCss();
                dialog.layout();
                var picture = dialog.snapshot(null, null);
                var text = (Color) ((Label) dialog.lookup(".content.label")).getTextFill();
                var behind = picture.getPixelReader().getColor(3, (int) picture.getHeight() - 3);
                assertEquals(theme == Theme.DARK, behind.getBrightness() < 0.5, theme + ": " + behind);
                assertTrue(Contrast.between(text, behind) >= Contrast.READABLE, theme + ": " + text);
                try {
                    Fx.save(picture, "dialog-" + theme);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            });
        }
    }

    @Test
    void createsEditsConnectsAndDeletesHosts() throws Exception {
        press("new-button");
        assertEquals("anna", field("host-user").getText());
        press("save-button");
        assertEquals("Scrivi un nome per l'host", error());
        write("host-name", "bastion");
        write("host-address", "bastion.test");
        write("host-port", "abc");
        press("save-button");
        assertEquals("La porta deve essere tra 1 e 65535", error());
        assertTrue(store.hosts().isEmpty());
        write("host-port", "2222");
        press("save-button");
        assertEquals("", error());
        var bastion = store.hosts().getFirst();

        press("new-button");
        write("host-name", "web");
        write("host-address", "web.test");
        run(() -> {
            this.<String>combo("host-group").getEditor().setText("Lavoro");
            this.<HostProfile>combo("host-jump").setValue(bastion);
            this.<AuthMethod>combo("host-auth").setValue(AuthMethod.KEY);
        });
        press("save-button");
        assertEquals("Scegli il file della chiave privata", error());
        run(() -> pane.lookupAll(".host-editor .button").stream().map(Button.class::cast)
                .filter(button -> button.getText().startsWith("Sfoglia")).findFirst().orElseThrow().fire());
        Fx.save(Fx.snapshot(pane), "hosts-editor");
        press("save-button");
        assertEquals("", error());
        Fx.save(Fx.snapshot(pane), "hosts-list");
        assertEquals(3, rows(), "two hosts and one group");

        press("connect-button");
        assertEquals("web", opened.getFirst().name());
        assertEquals(bastion.id(), opened.getFirst().jump());
        assertEquals("/tmp/chiave", opened.getFirst().keyFile());

        press("edit-button");
        write("host-name", "web-2");
        press("cancel-button");
        assertEquals("web", store.hosts().getLast().name());
        press("edit-button");
        write("host-name", "web-2");
        press("save-button");
        assertEquals("web-2", store.hosts().getLast().name());
        assertEquals(2, store.hosts().size());

        run(() -> list().getSelectionModel().selectFirst());
        press("delete-button");
        assertEquals("È il jump host di: web-2", error());
        run(() -> list().getSelectionModel().selectLast());
        answer = false;
        press("delete-button");
        assertEquals(2, store.hosts().size());
        answer = true;
        press("delete-button");
        assertEquals(List.of(bastion), ProfileStore.open(directory.resolve("profiles.json")).hosts());
    }

    @Test
    void searchesInEveryField() throws Exception {
        for (var name : List.of("alfa", "beta")) {
            store.save(new HostProfile(UUID.randomUUID(), name, "Gruppo " + name, name + ".test", 22,
                    "utente-" + name, AuthMethod.AUTO, "", null, null));
        }
        write("host-search", "x");
        assertEquals(0, rows());
        for (var text : List.of("ALFA", "gruppo alfa", "alfa.test", "utente-alfa")) {
            write("host-search", text);
            assertEquals(2, rows(), text);
        }
        write("host-search", "");
        assertEquals(4, rows());
        run(() -> list().getSelectionModel().selectFirst());
        assertTrue(Fx.call(() -> pane.lookup("#connect-button").isDisabled()), "a group cannot be opened");
    }

    @Test
    void connectsWithoutSaving() throws Exception {
        write("quick-connect", "host con spazi");
        press("quick-button");
        assertEquals("Scrivi utente@host oppure utente@host:porta", error());
        write("quick-connect", "marco@server.test:2200");
        press("quick-button");
        write("quick-connect", "server.test");
        press("quick-button");
        assertEquals(List.of("marco@[server.test]:2200", "anna@server.test"),
                quick.stream().map(SshHost::label).toList());
        assertTrue(store.hosts().isEmpty());
        assertEquals("", error());
    }

    private void press(String id) throws Exception {
        run(() -> {
            pane.applyCss();
            pane.layout();
            ((Button) pane.lookup("#" + id)).fire();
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

    private ListView<?> list() {
        return (ListView<?>) pane.lookup("#host-list");
    }

    private int rows() throws Exception {
        return Fx.call(() -> list().getItems().size());
    }

    private String error() throws Exception {
        return Fx.call(() -> ((Label) pane.lookup("#host-error")).getText());
    }

    private static void run(Runnable action) throws Exception {
        Fx.call(() -> {
            action.run();
            return null;
        });
    }
}
