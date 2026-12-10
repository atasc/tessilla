package app.tessilla.ui;

import app.tessilla.files.FileAccess;
import app.tessilla.profile.CollapsedGroups;
import app.tessilla.profile.HostProfile;
import app.tessilla.profile.HostShortcuts;
import app.tessilla.profile.ProfileStore;
import app.tessilla.settings.TerminalColors;
import app.tessilla.ssh.AuthMethod;
import app.tessilla.ssh.PortForward;
import app.tessilla.ssh.SshHost;
import app.tessilla.settings.Theme;
import app.tessilla.testing.Contrast;
import app.tessilla.testing.Fx;
import app.tessilla.testing.IsolatedInput;
import app.tessilla.testing.Menus;
import app.tessilla.vault.TestVaults;
import app.tessilla.vault.Vault;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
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
import org.junit.jupiter.api.io.TempDir;

import app.tessilla.terminal.ColorSchemes;
import javafx.scene.control.TabPane;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Collectors;

import static app.tessilla.testing.Fx.await;
import static app.tessilla.testing.Fx.run;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class HostsPaneTest {

    @TempDir
    Path directory;

    private final List<HostProfile> opened = new ArrayList<>();
    private final List<String> questions = new ArrayList<>();
    private final List<SshHost> quick = new ArrayList<>();
    private List<TerminalColors> customSchemes = List.of();
    private Optional<Path> tabbyFile = Optional.empty();
    private Vault vault;
    private boolean answer = true;
    private ProfileStore store;
    private CollapsedGroups groups;
    private HostShortcuts shortcuts;
    private HostsPane pane;
    private final Themes themes = new Themes();
    private Stage stage;
    private final List<HostProfile> withFiles = new ArrayList<>();
    private String browsedFrom;
    private IsolatedInput input;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        store = ProfileStore.open(directory.resolve("profiles.json"));
        groups = new CollapsedGroups(directory.resolve("host-groups.json"));
        shortcuts = new HostShortcuts(directory.resolve("recent-hosts.json"), directory.resolve("favorite-hosts.json"));
        vault = TestVaults.at(directory.resolve("vault.json"));
        run(() -> {
            pane = new HostsPane(store, groups, shortcuts, "anna", current -> {
                        browsedFrom = current;
                        return Optional.of(Path.of("/tmp/chiave"));
                    },
                    () -> tabbyFile, vault, directory, () -> { }, () -> customSchemes, (question, action) -> {
                        questions.add(action + ": " + question);
                        return answer;
                    },
                    opened::addAll, withFiles::add, quick::add);
            stage = new Stage();
            input = new IsolatedInput(stage);
            stage.setTitle("Tessilla UI test");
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
    void rowsAlternateInBothThemes() throws Exception {
        for (var name : List.of("alfa", "beta", "gamma", "delta")) {
            store.save(new HostProfile(UUID.randomUUID(), name, "Server", name + ".test", 22,
                    "anna", AuthMethod.AUTO, "", null, null));
        }
        store.save(new HostProfile(UUID.randomUUID(), "omega", "Test", "omega.test", 22,
                "anna", AuthMethod.AUTO, "", null, null));
        // Reloads the list.
        write("host-search", "x");
        write("host-search", "");
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> {
                themes.set(theme);
                list().getSelectionModel().clearAndSelect(3);
                pane.applyCss();
                pane.layout();
            });
            // Rows: group, four hosts (the third one is selected), group, host, then empty rows.
            var colors = Fx.call(() -> pane.lookupAll(".list-cell").stream().map(ListCell.class::cast)
                    .filter(cell -> cell.getIndex() >= 0 && cell.isVisible())
                    .collect(Collectors.toMap(ListCell::getIndex, HostsPaneTest::background, (a, _) -> a)));
            assertNotEquals(colors.get(1), colors.get(2), theme + ": rows do not alternate");
            assertEquals(colors.get(2), colors.get(4), theme.toString());
            assertNotEquals(colors.get(1), colors.get(3), theme + ": selected row");
            assertNotEquals(colors.get(2), colors.get(3), theme + ": selected row");
            assertEquals(colors.get(0), colors.get(5), theme + ": groups have the same color on every row");
            assertEquals(colors.get(8), colors.get(9), theme + ": empty rows do not alternate");
            for (int row = 1; row <= 4; row++) {
                int index = row;
                var text = (Color) Fx.call(() -> pane.lookupAll(".list-cell").stream().map(ListCell.class::cast)
                        .filter(cell -> cell.getIndex() == index).findFirst().orElseThrow().getTextFill());
                assertTrue(Contrast.between(text, colors.get(row)) >= Contrast.READABLE, theme + ": row " + row);
            }
            Fx.save(Fx.snapshot(pane), "rows-" + theme);
        }
    }

    private static Color background(ListCell<?> cell) {
        return (Color) cell.getBackground().getFills().getLast().getFill();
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

    /** Otherwise, the next change in this window would remove the imported hosts. */
    @Test
    void hostsImportedWhileAFormIsOpenAreKept() throws Exception {
        var imported = new HostProfile(UUID.randomUUID(), "importato", "", "importato.test", 22,
                "anna", AuthMethod.AUTO, "", null, null);
        press("new-button");
        write("host-name", "nuovo");
        write("host-address", "nuovo.test");
        run(() -> {
            try {
                store.merge(List.of(imported), false);
            } catch (IOException e) {
                throw new AssertionError(e);
            }
            pane.reload();
        });
        assertEquals("nuovo", field("host-name").getText());
        press("save-button");
        assertEquals("", error());
        assertEquals(List.of("importato", "nuovo"), ProfileStore.open(directory.resolve("profiles.json")).hosts()
                .stream().map(HostProfile::name).toList());
        assertEquals(2, Fx.call(() -> list().getItems().size()));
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
        write("host-key", "/srv/chiavi/web.pem");
        run(() -> pane.lookupAll(".host-editor .button").stream().map(Button.class::cast)
                .filter(button -> button.getText().startsWith("Sfoglia")).findFirst().orElseThrow().fire());
        assertEquals("/srv/chiavi/web.pem", browsedFrom);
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

        // web is also among the recent hosts, at the top.
        int bastionRow = hostRow("bastion");
        run(() -> list().getSelectionModel().clearAndSelect(bastionRow));
        press("delete-button");
        assertEquals("È il jump host di: web-2", error());
        run(() -> list().getSelectionModel().clearAndSelect(list().getItems().size() - 1));
        answer = false;
        press("delete-button");
        assertEquals(2, store.hosts().size());
        answer = true;
        press("delete-button");
        assertEquals(List.of(bastion), ProfileStore.open(directory.resolve("profiles.json")).hosts());
    }

    @Test
    void opensEverySelectedHost() throws Exception {
        // Rows: group, a, b, c, group, d, e, f.
        for (var name : List.of("a", "b", "c", "d", "e", "f")) {
            store.save(new HostProfile(UUID.randomUUID(), name, name.compareTo("d") < 0 ? "Lan" : "Web",
                    name + ".test", 22, "anna", AuthMethod.AUTO, "", null, null));
        }
        write("host-search", "x");
        write("host-search", "");
        click(5, false, false, 1);
        assertEquals("Connetti", connectText());
        click(1, true, false, 1);
        assertEquals("Connetti (2)", connectText());
        for (var button : List.of("edit-button", "duplicate-button", "files-button")) {
            assertTrue(Fx.call(() -> pane.lookup("#" + button).isDisabled()), button);
        }
        themes("hosts-multiple");
        press("connect-button");
        assertEquals(List.of("a", "d"), openedNames(), "the order of the list, not of the clicks");

        // The name of the group in the middle is not a host.
        click(2, false, false, 1);
        click(5, false, true, 1);
        assertEquals("Connetti (3)", connectText());
        key(KeyCode.ENTER, false);
        assertEquals(List.of("b", "c", "d"), openedNames());
        assertEquals(List.of(), questions);

        // Quick clicks that change the selection must not connect.
        click(6, true, false, 1);
        click(6, true, false, 2);
        assertEquals(List.of(), openedNames());

        // A search keeps the selected hosts that it still shows.
        click(1, false, false, 1);
        click(2, true, false, 1);
        write("host-search", "a.test");
        assertEquals("Connetti", connectText());
        assertFalse(Fx.call(() -> pane.lookup("#edit-button").isDisabled()));
        write("host-search", "");

        click(1, false, false, 1);
        key(KeyCode.A, true);
        assertEquals("Connetti (6)", connectText());
        answer = false;
        key(KeyCode.ENTER, false);
        assertEquals(List.of(), openedNames());
        assertEquals(1, questions.size());
        assertTrue(questions.getFirst().startsWith("Connetti: Connettersi a 6 host?"), questions.getFirst());
        answer = true;
        press("connect-button");
        assertEquals(List.of("a", "b", "c", "d", "e", "f"), openedNames());

        // A plain double click opens only that host. The hosts opened before are now also at the top.
        int c = hostRow("c");
        click(c, false, false, 1);
        click(c, false, false, 2);
        assertEquals(List.of("c"), openedNames());
        run(() -> list().getSelectionModel().clearAndSelect(0));
        assertTrue(Fx.call(() -> pane.lookup("#connect-button").isDisabled()), "only a section is selected");
        press("new-button");
        press("cancel-button");
        assertEquals("Connetti", connectText());
    }

    /** Rows: group, a, b, c, group, d, e, f. */
    private void saveTwoGroups() throws Exception {
        for (var name : List.of("a", "b", "c", "d", "e", "f")) {
            store.save(new HostProfile(UUID.randomUUID(), name, name.compareTo("d") < 0 ? "Lan" : "Web",
                    name + ".test", 22, "anna", AuthMethod.AUTO, "", null, null));
        }
        run(pane::reload);
    }

    @Test
    void hostsInACollapsedGroupAreNeitherSelectedNorDeleted() throws Exception {
        saveTwoGroups();
        assertEquals(List.of("Lan (3)", "a", "b", "c", "Web (3)", "d", "e", "f"), rowTexts());
        clickChoice(1, 1);
        clickChoice(5, 1);
        assertSelection(false, true, "Elimina (2)");
        click(0, false, false, 1);
        assertEquals(List.of("Lan (3)", "Web (3)", "d", "e", "f"), rowTexts());
        assertSelection(false, true, "Elimina");
        assertEquals("Seleziona tutti (3)", Fx.call(() -> selectAll().getText()));
        themes("hosts-collapsed");
        key(KeyCode.ENTER, false);
        assertEquals(List.of("d"), openedNames(), "the click on the group must keep the other selected hosts");

        pressSelectAll();
        assertSelection(true, false, "Elimina (3)");
        run(() -> list().getSelectionModel().selectAll());
        press("delete-button");
        assertEquals("Elimina: Eliminare 3 host? Non si può annullare.\n\nd, e, f", questions.getLast());
        assertEquals(List.of("a", "b", "c"), savedNames());

        // With every group collapsed there is nothing to select.
        assertEquals(List.of("Lan (3)"), rowTexts());
        assertTrue(Fx.call(() -> selectAll().isDisabled()));
        click(0, false, false, 1);
        assertEquals(List.of("Lan (3)", "a", "b", "c"), rowTexts());
        assertSelection(false, false, "Elimina");
    }

    /** The rows move after the first click of a double click: the second one can be on a host. */
    @Test
    void quickClicksOnAGroupNeverConnect() throws Exception {
        saveTwoGroups();
        click(4, false, false, 1);
        assertEquals(5, rows());
        click(3, false, false, 2);
        assertEquals(List.of(), openedNames());
        click(0, false, false, 1);
        click(0, false, false, 2);
        assertEquals(List.of("Lan (3)", "a", "b", "c", "Web (3)"), rowTexts());
        assertEquals(List.of(), openedNames());
        click(3, false, false, 1);
        click(3, false, false, 2);
        assertEquals(List.of("c"), openedNames(), "a real double click must still connect");
    }

    @Test
    void searchShowsTheHostsOfCollapsedGroups() throws Exception {
        saveTwoGroups();
        click(0, false, false, 1);
        write("host-search", "a.test");
        assertEquals(List.of("Lan (1)", "a"), rowTexts());
        click(0, false, false, 1);
        assertEquals(List.of("Lan (1)", "a"), rowTexts(), "the results must stay visible");
        write("host-search", "  ");
        assertEquals(List.of("Lan (3)", "Web (3)", "d", "e", "f"), rowTexts());
    }

    @Test
    void groupsCanBeChangedWithTheKeyboard() throws Exception {
        saveTwoGroups();
        var closed = List.of("Lan (3)", "Web (3)", "d", "e", "f");
        var open = List.of("Lan (3)", "a", "b", "c", "Web (3)", "d", "e", "f");
        run(() -> list().getSelectionModel().clearAndSelect(0));
        for (var code : List.of(KeyCode.LEFT, KeyCode.LEFT)) {
            key(code, false);
            assertEquals(closed, rowTexts());
        }
        for (var code : List.of(KeyCode.RIGHT, KeyCode.RIGHT)) {
            key(code, false);
            assertEquals(open, rowTexts());
        }
        for (var code : List.of(KeyCode.SPACE, KeyCode.ENTER)) {
            key(code, false);
            assertEquals(closed, rowTexts());
            key(code, false);
            assertEquals(open, rowTexts());
            assertEquals(0, Fx.call(() -> list().getFocusModel().getFocusedIndex()).intValue());
        }
        assertEquals(List.of(), openedNames());
    }

    @Test
    void collapsedGroupsAreRememberedAndOpenForASavedHost() throws Exception {
        saveTwoGroups();
        // This host is in no group, so it cannot be hidden.
        store.save(new HostProfile(UUID.randomUUID(), "solo", "", "solo.test", 22, "anna", AuthMethod.AUTO, "",
                null, null));
        run(pane::reload);
        click(1, false, false, 1);
        click(2, false, false, 1);
        assertEquals(List.of("solo", "Lan (3)", "Web (3)"), rowTexts());
        assertTrue(new CollapsedGroups(directory.resolve("host-groups.json")).contains("lan"));
        press("new-button");
        press("cancel-button");
        assertEquals(List.of("solo", "Lan (3)", "Web (3)"), rowTexts());

        press("new-button");
        write("host-name", "nuovo");
        write("host-address", "nuovo.test");
        run(() -> this.<String>combo("host-group").getEditor().setText("web"));
        press("save-button");
        assertEquals("", error());
        assertTrue(rowTexts().contains("nuovo"), "a saved host must be visible: " + rowTexts());
        assertTrue(rowTexts().contains("Lan (3)") && !rowTexts().contains("a"), "the other group must not change");
        press("connect-button");
        assertEquals(List.of("nuovo"), openedNames());
        assertFalse(new CollapsedGroups(directory.resolve("host-groups.json")).contains("Web"));
    }

    @Test
    void eachRowOpensATerminalOrTheFiles() throws Exception {
        for (var name : List.of("alfa", "beta")) {
            store.save(new HostProfile(UUID.randomUUID(), name, "", name + ".test", 22, "anna", AuthMethod.AUTO, "",
                    null, null));
        }
        run(pane::reload);
        assertEquals(List.of("alfa", "beta"), rowTexts().subList(0, 2));
        int alfa = hostRow("alfa");
        int beta = hostRow("beta");
        click(alfa, false, false, 1);
        // The buttons show on the selected row and under the mouse only.
        assertTrue(Fx.call(() -> buttonOf(alfa, "row-files").getParent().isVisible()));
        assertFalse(Fx.call(() -> buttonOf(beta, "row-files").getParent().isVisible()));
        assertEquals("Apri i file di alfa", Fx.call(() -> buttonOf(alfa, "row-files").getAccessibleText()));
        assertEquals("Apri un terminale su beta", Fx.call(() -> buttonOf(beta, "row-terminal").getAccessibleText()));
        // They end at the right side of the row.
        double rowEnd = Fx.call(() -> {
            var cell = pane.lookupAll(".list-cell").stream().map(ListCell.class::cast)
                    .filter(candidate -> candidate.getIndex() == alfa && candidate.isVisible()).findFirst().orElseThrow();
            return cell.localToScene(cell.getLayoutBounds()).getMaxX();
        });
        double filesEnd = Fx.call(() -> {
            var files = buttonOf(alfa, "row-files");
            return files.localToScene(files.getLayoutBounds()).getMaxX();
        });
        assertTrue(rowEnd - filesEnd < 30, rowEnd + " " + filesEnd);
        Fx.save(Fx.snapshot(pane), "hosts-row-buttons");

        clickInRow(() -> buttonOf(alfa, "row-files"));
        assertEquals(List.of("alfa"), withFiles.stream().map(HostProfile::name).toList());
        assertEquals(List.of(), openedNames());
        int betaNow = hostRow("beta");
        clickInRow(() -> buttonOf(betaNow, "row-terminal"));
        assertEquals(List.of("beta"), openedNames());
        assertEquals(1, withFiles.size());
    }

    @Test
    void showsRecentAndFavoriteHostsFirst() throws Exception {
        saveTwoGroups();
        run(pane::reload);
        var groupsOnly = List.of("Lan (3)", "a", "b", "c", "Web (3)", "d", "e", "f");
        assertEquals(groupsOnly, rowTexts());
        click(6, false, false, 1);
        click(6, false, false, 2);
        assertEquals(List.of("e"), openedNames());
        click(2, false, false, 1);
        press("files-button");
        assertEquals("b", withFiles.getLast().name());
        assertEquals(groupsOnly, rowTexts(), "the rows must not move under the mouse");

        run(pane::reload);
        assertEquals(List.of("Recenti (2)", "b", "e", "Lan (3)", "a", "b", "c", "Web (3)", "d", "e", "f"),
                rowTexts());
        assertEquals("Connetti", connectText(), "b is still selected, once");
        assertEquals("Aggiungi d ai preferiti", starText(hostRow("d")));
        clickStar(hostRow("d"));
        // Only the first rows are visible.
        assertEquals(13, rows());
        assertEquals(List.of("Recenti (2)", "b", "e", "Preferiti (1)", "d", "Lan (3)", "a", "b", "c", "Web (3)"),
                rowTexts().subList(0, 10));
        assertEquals(List.of(), openedNames());
        assertEquals("Connetti", connectText(), "the star does not select its row");
        assertEquals("Togli d dai preferiti", starText(4));
        assertEquals("Togli d dai preferiti", starText(hostRow("d")));
        themes("hosts-shortcuts");

        // A host is chosen once, wherever it is chosen, and the hosts open in the order of their groups.
        click(2, false, false, 1);
        click(hostRow("e"), true, false, 1);
        click(hostRow("a"), true, false, 1);
        assertEquals("Connetti (2)", connectText());
        assertEquals("Seleziona tutti (6)", Fx.call(() -> selectAll().getText()));
        assertTrue(Fx.call(() -> selectAll().isIndeterminate()));
        press("connect-button");
        assertEquals(List.of("a", "e"), openedNames());
        pressSelectAll();
        assertEquals("Connetti (6)", connectText());
        assertFalse(Fx.call(() -> selectAll().isIndeterminate()));

        // A search shows each host once, in its group.
        write("host-search", "d");
        assertEquals(List.of("Web (1)", "d"), rowTexts());
        write("host-search", "");
        assertEquals(List.of("Recenti (3)", "a", "e", "b", "Preferiti (1)", "d"), rowTexts().subList(0, 6));

        var saved = new HostShortcuts(directory.resolve("recent-hosts.json"), directory.resolve("favorite-hosts.json"));
        assertEquals(List.of("a", "e", "b"), saved.recent(store.hosts()).stream().map(HostProfile::name).toList());
        assertEquals(List.of("d"), saved.favorites(store.hosts()).stream().map(HostProfile::name).toList());

        clickStar(5);
        assertEquals(List.of("Recenti (3)", "a", "e", "b", "Lan (3)"), rowTexts().subList(0, 5));
        assertEquals(List.of(), new HostShortcuts(directory.resolve("recent-hosts.json"),
                directory.resolve("favorite-hosts.json")).favorites(store.hosts()));
    }

    @Test
    void addsAHostWithoutAGroupToTheFavorites() throws Exception {
        // Hosts saved without a group are listed flat, with no group row above them.
        for (int number = 1; number <= 21; number++) {
            store.save(new HostProfile(UUID.randomUUID(), "dev-" + number, "", "dev-" + number + ".test",
                    22, "anna", AuthMethod.AUTO, "", null, null));
        }
        run(pane::reload);
        assertEquals(21, rows());
        // No group row: the hosts are listed one after the other. This also lays the cells out.
        assertEquals(List.of("dev-1", "dev-10", "dev-11"), rowTexts().subList(0, 3));

        int row = hostRow("dev-1");
        assertEquals("Aggiungi dev-1 ai preferiti", starText(row));
        clickStar(row);
        assertEquals("Preferiti (1)", rowTexts().getFirst());
        assertEquals("Togli dev-1 dai preferiti", starText(hostRow("dev-1")));
        assertEquals(List.of("dev-1"), new HostShortcuts(directory.resolve("recent-hosts.json"),
                directory.resolve("favorite-hosts.json")).favorites(store.hosts())
                .stream().map(HostProfile::name).toList());

        clickStar(hostRow("dev-1"));
        assertEquals(List.of(), new HostShortcuts(directory.resolve("recent-hosts.json"),
                directory.resolve("favorite-hosts.json")).favorites(store.hosts()));
    }

    private Button starOf(int row) {
        return (Button) pane.lookupAll(".list-cell").stream().map(ListCell.class::cast)
                .filter(cell -> cell.getIndex() == row && cell.isVisible())
                .findFirst().orElseThrow().getGraphic().lookup(".favorite-button");
    }

    private String starText(int row) throws Exception {
        return Fx.call(() -> {
            pane.applyCss();
            pane.layout();
            return starOf(row).getAccessibleText();
        });
    }

    /** Clicks the star of a row with the mouse. */
    private void clickStar(int row) throws Exception {
        clickInRow(() -> starOf(row));
    }

    private Button buttonOf(int row, String style) {
        return (Button) pane.lookupAll(".list-cell").stream().map(ListCell.class::cast)
                .filter(cell -> cell.getIndex() == row && cell.isVisible())
                .findFirst().orElseThrow().getGraphic().lookup("." + style);
    }

    private void clickInRow(Supplier<Button> button) throws Exception {
        run(() -> {
            pane.applyCss();
            pane.layout();
            var star = button.get();
            var point = star.localToScene(star.getWidth() / 2, star.getHeight() / 2);
            input.send(star, new MouseEvent(MouseEvent.MOUSE_ENTERED, point.getX(), point.getY(), 0, 0,
                    MouseButton.NONE, 0, false, false, false, false, false, false, false, false, false, true, null));
            for (var type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
                input.send(star, new MouseEvent(type, point.getX(), point.getY(), 0, 0, MouseButton.PRIMARY, 1,
                        false, false, false, false, type == MouseEvent.MOUSE_PRESSED, false, false, false, false,
                        true, null));
            }
        });
    }

    /** Texts of the rows, without the addresses of the hosts. */
    private List<String> rowTexts() throws Exception {
        return Fx.call(() -> {
            pane.applyCss();
            pane.layout();
            int count = list().getItems().size();
            return pane.lookupAll(".list-cell").stream().map(ListCell.class::cast)
                    .filter(cell -> cell.isVisible() && cell.getIndex() >= 0 && cell.getIndex() < count)
                    .sorted(java.util.Comparator.comparingInt(ListCell::getIndex))
                    .map(cell -> cell.getText().split("   ")[0]).toList();
        });
    }

    @Test
    void checkboxesSelectHostsToDeleteTogether() throws Exception {
        // Rows: group, a, b, c, group, d, e, f.
        for (var name : List.of("a", "b", "c", "d", "e", "f")) {
            store.save(new HostProfile(UUID.randomUUID(), name, name.compareTo("d") < 0 ? "Lan" : "Web",
                    name + ".test", 22, "anna", AuthMethod.AUTO, "", null, null));
        }
        run(pane::reload);
        assertSelection(false, false, "Elimina");
        assertTrue(Fx.call(() -> pane.lookup("#delete-button").isDisabled()));

        clickChoice(1, 1);
        assertSelection(false, true, "Elimina");
        clickChoice(5, 1);
        assertSelection(false, true, "Elimina (2)");
        themes("hosts-checkboxes");
        // Quick clicks select and deselect, but never connect.
        clickChoice(6, 1);
        clickChoice(6, 2);
        assertSelection(false, true, "Elimina (2)");
        assertEquals(List.of(), openedNames());
        answer = false;
        press("delete-button");
        assertEquals("Elimina: Eliminare 2 host? Non si può annullare.\n\na, d", questions.getLast());
        assertEquals(6, store.hosts().size());
        assertSelection(false, true, "Elimina (2)");
        answer = true;
        press("delete-button");
        assertEquals(List.of("b", "c", "e", "f"), savedNames());
        assertSelection(false, false, "Elimina");

        // The hosts hidden by the search are neither selected nor deleted.
        write("host-search", "web");
        pressSelectAll();
        assertSelection(true, false, "Elimina (2)");
        assertEquals("Seleziona tutti (2)", Fx.call(() -> selectAll().getText()));
        write("host-search", "");
        assertSelection(false, true, "Elimina (2)");
        write("host-search", "web");
        press("delete-button");
        assertEquals(List.of("b", "c"), savedNames());

        write("host-search", "");
        clickChoice(1, 1);
        pressSelectAll();
        assertSelection(true, false, "Elimina (2)");
        pressSelectAll();
        assertSelection(false, false, "Elimina");
        pressSelectAll();
        press("delete-button");
        assertEquals(List.of(), savedNames());
        assertTrue(Fx.call(() -> selectAll().isDisabled()));
    }

    @Test
    void deletesAJumpHostOnlyWithTheHostsThatUseIt() throws Exception {
        var jump = new HostProfile(UUID.randomUUID(), "bastion", "", "bastion.test", 22, "anna", AuthMethod.AUTO,
                "", null, null);
        store.save(jump);
        for (var name : List.of("nas", "web")) {
            store.save(new HostProfile(UUID.randomUUID(), name, "", name + ".test", 22, "anna", AuthMethod.AUTO,
                    "", name.equals("web") ? jump.id() : null, null));
        }
        run(pane::reload);
        clickChoice(0, 1);
        clickChoice(1, 1);
        press("delete-button");
        assertEquals("bastion è il jump host di: web", error());
        assertEquals(List.of("bastion", "nas", "web"), savedNames());
        pressSelectAll();
        press("delete-button");
        assertEquals("", error());
        assertEquals(List.of(), savedNames());
    }

    @Test
    void theQuestionDoesNotShowTooManyNames() throws Exception {
        for (int i = 10; i < 22; i++) {
            store.save(new HostProfile(UUID.randomUUID(), "h" + i, "", "h.test", 22, "anna", AuthMethod.AUTO, "",
                    null, null));
        }
        run(pane::reload);
        pressSelectAll();
        themes("hosts-all-selected");
        answer = false;
        press("delete-button");
        assertTrue(questions.getLast().endsWith("h18, h19 e altri 2"), questions.getLast());
        assertEquals(12, store.hosts().size());
    }

    private void assertSelection(boolean all, boolean some, String deleteText) throws Exception {
        assertEquals(all, Fx.call(() -> selectAll().isSelected()), "all");
        assertEquals(some, Fx.call(() -> selectAll().isIndeterminate()), "some");
        assertEquals(deleteText, Fx.call(() -> ((Button) pane.lookup("#delete-button")).getText()));
        run(() -> {
            pane.applyCss();
            pane.layout();
            pane.lookupAll(".list-cell").stream().map(ListCell.class::cast)
                    .filter(cell -> cell.isVisible() && cell.getGraphic() != null && choiceOf(cell) != null)
                    .forEach(cell -> assertEquals(cell.isSelected(), choiceOf(cell).isSelected()));
        });
    }

    private static CheckBox choiceOf(ListCell<?> cell) {
        return (CheckBox) cell.getGraphic().lookup(".check-box");
    }

    private CheckBox selectAll() {
        return (CheckBox) pane.lookup("#select-all");
    }

    private void pressSelectAll() throws Exception {
        run(() -> selectAll().fire());
    }

    private List<String> savedNames() throws Exception {
        return ProfileStore.open(directory.resolve("profiles.json")).hosts().stream().map(HostProfile::name).toList();
    }

    /** Clicks the checkbox of a row with the mouse. */
    private void clickChoice(int row, int count) throws Exception {
        run(() -> {
            pane.applyCss();
            pane.layout();
            var choice = choiceOf(pane.lookupAll(".list-cell").stream().map(ListCell.class::cast)
                    .filter(cell -> cell.getIndex() == row && cell.isVisible())
                    .findFirst().orElseThrow());
            var point = choice.localToScene(5, 5);
            input.send(choice, new MouseEvent(MouseEvent.MOUSE_ENTERED, point.getX(), point.getY(), 0, 0,
                    MouseButton.NONE, 0, false, false, false, false, false, false, false, false, false, true, null));
            for (var type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
                input.send(choice, new MouseEvent(type, point.getX(), point.getY(), 0, 0, MouseButton.PRIMARY, count,
                        false, false, false, false, type == MouseEvent.MOUSE_PRESSED, false, false, false, false,
                        true, null));
            }
        });
    }

    private String connectText() throws Exception {
        return Fx.call(() -> ((Button) pane.lookup("#connect-button")).getText());
    }

    /** Names of the hosts opened since the last call. */
    private List<String> openedNames() {
        var names = opened.stream().map(HostProfile::name).toList();
        opened.clear();
        return names;
    }

    private void click(int row, boolean ctrl, boolean shift, int count) throws Exception {
        run(() -> {
            pane.applyCss();
            pane.layout();
            var cell = pane.lookupAll(".list-cell").stream().map(ListCell.class::cast)
                    .filter(candidate -> candidate.getIndex() == row && candidate.isVisible())
                    .findFirst().orElseThrow();
            var point = cell.localToScene(5, 5);
            for (var type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
                input.send(cell, new MouseEvent(type, point.getX(), point.getY(), 0, 0, MouseButton.PRIMARY, count,
                        shift, ctrl, false, false, type == MouseEvent.MOUSE_PRESSED, false, false, false, false, true, null));
            }
        });
    }

    private void key(KeyCode code, boolean ctrl) throws Exception {
        run(() -> input.send(list(), new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, ctrl, false, false)));
    }

    @Test
    void duplicatesAHostOnlyWhenSaved() throws Exception {
        assertTrue(Fx.call(() -> pane.lookup("#duplicate-button").isDisabled()), "nothing is selected");
        // The vault is locked: the credential must be kept even if its name is not known.
        var jump = new HostProfile(UUID.randomUUID(), "bastion", "Lavoro", "bastion.test", 22,
                "anna", AuthMethod.AUTO, "", null, null);
        var original = new HostProfile(UUID.randomUUID(), "web", "Lavoro", "web.test", 2222, "marco",
                AuthMethod.KEY, "~/.ssh/web", jump.id(), UUID.randomUUID(),
                List.of(new PortForward(PortForward.Kind.LOCAL, "127.0.0.1", 8080, "db.test", 5432)), false,
                new FileAccess(FileAccess.Protocol.SCP, "sudo su -"), "sudo su -", ColorSchemes.community().get(5));
        store.save(jump);
        store.save(original);
        // Reloads the list.
        write("host-search", "web");
        run(() -> list().getSelectionModel().clearAndSelect(list().getItems().size() - 1));

        press("duplicate-button");
        assertEquals("web (copia)", field("host-name").getText());
        themes("hosts-duplicate");
        press("cancel-button");
        assertEquals(List.of(jump, original), store.hosts());

        press("duplicate-button");
        press("save-button");
        assertEquals("", error());
        var hosts = ProfileStore.open(directory.resolve("profiles.json")).hosts();
        assertEquals(3, hosts.size());
        assertEquals(original, hosts.get(1), "the original must not change");
        var copy = hosts.get(2);
        assertNotEquals(original.id(), copy.id());
        assertEquals(new HostProfile(copy.id(), "web (copia)", original.group(), original.host(), original.port(),
                original.user(), original.auth(), original.keyFile(), original.jump(), original.credential(),
                original.forwards(), original.reuse(), original.files(), original.startCommand(),
                original.colors()), copy);
        press("connect-button");
        assertEquals(copy, opened.getFirst(), "the copy must be selected");
        themes("hosts-duplicated");
    }

    private void themes(String picture) throws Exception {
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> {
                themes.set(theme);
                pane.applyCss();
                pane.layout();
            });
            Fx.save(Fx.snapshot(pane), picture + "-" + theme);
        }
    }

    @Test
    void editsForwardedPortsAndSharing() throws Exception {
        press("new-button");
        write("host-name", "web");
        write("host-address", "web.test");
        press("forward-add");
        assertTrue(forwardProblem().contains("porte"), forwardProblem());
        write("forward-bind-port", "8080");
        write("forward-target-host", "db.test");
        write("forward-target-port", "5432");
        press("forward-add");
        assertEquals("", forwardProblem());
        write("forward-bind-port", "8080");
        write("forward-target-port", "5432");
        press("forward-add");
        assertTrue(forwardProblem().contains("già"));
        run(() -> {
            this.<PortForward.Kind>combo("forward-kind").setValue(PortForward.Kind.DYNAMIC);
            ((CheckBox) pane.lookup("#host-reuse")).setSelected(false);
            assertTrue(((CheckBox) pane.lookup("#host-sudo-password")).isSelected(), "on by default");
            ((CheckBox) pane.lookup("#host-sudo-password")).setSelected(false);
        });
        write("forward-bind-port", "1080");
        press("forward-add");
        Fx.save(Fx.snapshot(pane), "hosts-forwards");
        press("save-button");
        assertEquals("", error());
        var saved = ProfileStore.open(directory.resolve("profiles.json")).hosts().getFirst();
        assertEquals(List.of("Locale 127.0.0.1:8080 → db.test:5432", "SOCKS 127.0.0.1:1080"),
                saved.forwards().stream().map(PortForward::label).toList());
        assertEquals(false, saved.reuse());
        assertFalse(saved.offersSudoPassword());

        press("edit-button");
        run(() -> ((ListView<?>) pane.lookup("#host-forwards")).getSelectionModel().selectFirst());
        press("forward-remove");
        press("save-button");
        assertEquals(1, store.hosts().getFirst().forwards().size());
        assertEquals(false, store.hosts().getFirst().reuse());
        assertFalse(store.hosts().getFirst().offersSudoPassword());
    }

    private String forwardProblem() throws Exception {
        return Fx.call(() -> ((Label) pane.lookup("#forward-problem")).getText());
    }

    @Test
    void importsOnlyTheChosenHosts() throws Exception {
        press("import-button");
        press("import-ssh");
        await("no error", () -> importError().startsWith("Non esiste"));
        Files.createDirectories(directory.resolve(".ssh"));
        Files.writeString(directory.resolve(".ssh/config"), """
                Host bastion
                    HostName bastion.test
                Host web
                    ProxyJump bastion
                    LocalForward *:8080 db.test:80
                Host escluso
                    ProxyCommand nc %h %p
                """);
        press("import-ssh");
        await("no hosts", () -> pane.lookup("#import-list") != null);
        Fx.save(Fx.snapshot(pane), "import-1-hosts");
        assertTrue(texts().contains("escluso non è stato importato"));
        assertTrue(texts().contains("Jump host: bastion"));
        assertTrue(texts().contains("altri computer"));
        assertTrue(store.hosts().isEmpty(), "nothing may be saved before choosing");
        run(() -> choices().forEach(choice -> choice.setSelected(false)));
        press("import-save");
        assertEquals("Scegli almeno un host", importError());
        run(() -> choices().get(1).setSelected(true));
        press("import-save");
        assertEquals(List.of("bastion", "web"), store.hosts().stream().map(HostProfile::name).toList());
        assertEquals(store.hosts().getFirst().id(), store.hosts().getLast().jump());
        assertTrue(notice().contains("jump host aggiunti: 1"), notice());

        press("import-button");
        press("import-ssh");
        await("no hosts", () -> pane.lookup("#import-list") != null);
        assertTrue(Fx.call(() -> choices().stream().noneMatch(CheckBox::isSelected)), "saved hosts stay unselected");
        press("import-cancel");
        assertEquals("", notice(), "the old summary must be gone");
        assertEquals(2, store.hosts().size());
        assertEquals(3, rows());
    }

    @Test
    void importsPasswordsOnlyIntoAnUnlockedVault() throws Exception {
        String stored;
        try (var resource = HostProfile.class.getResourceAsStream("/app/tessilla/importing/tabby-vault.json")) {
            stored = new String(resource.readAllBytes());
        }
        tabbyFile = Optional.of(Files.writeString(directory.resolve("config.yaml"), "vault: " + stored + """

                profiles:
                  - {type: ssh, name: web_1, options: {host: web.test, port: 2222, user: anna}}
                """));
        openTabby("sbagliata");
        await("no error", () -> importError().startsWith("Passphrase errata"));
        assertEquals("", Fx.call(() -> field("import-passphrase").getText()));
        write("import-passphrase", "passphrase-di-prova-è");
        press("import-unlock");
        await("no hosts", () -> pane.lookup("#import-list") != null);
        assertTrue(Fx.call(() -> pane.lookup("#import-passwords").isDisabled()), "the vault does not exist yet");
        assertEquals("web_1", Fx.call(() -> choices().getFirst().getText().split(" ")[0]));
        press("import-save");
        assertEquals(null, store.hosts().getFirst().credential());
        store.delete(store.hosts().getFirst().id());

        vault.create("password-principale");
        openTabby("passphrase-di-prova-è");
        await("no hosts", () -> pane.lookup("#import-list") != null);
        Fx.save(Fx.snapshot(pane), "import-2-passwords");
        press("import-save");
        assertEquals(vault.credentials().orElseThrow().getFirst().id(), store.hosts().getFirst().credential());
        assertTrue(notice().contains("credenziali: 1"));
    }

    private void openTabby(String passphrase) throws Exception {
        press("import-button");
        press("import-tabby-file");
        await("no passphrase page", () -> pane.lookup("#import-passphrase") != null);
        write("import-passphrase", passphrase);
        press("import-unlock");
    }

    /** The contents of a scroll pane exist only after a layout. */
    private List<CheckBox> choices() {
        pane.applyCss();
        pane.layout();
        return pane.lookupAll("#import-list .check-box").stream().map(CheckBox.class::cast).toList();
    }

    private String texts() throws Exception {
        return Fx.call(() -> {
            pane.applyCss();
            pane.layout();
            return pane.lookupAll("#import-list .label").stream().map(node -> ((Label) node).getText())
                    .collect(Collectors.joining("\n"));
        });
    }

    private String importError() {
        return ((Label) pane.lookup("#import-error")).getText();
    }

    private String notice() throws Exception {
        return Fx.call(() -> ((Label) pane.lookup("#host-notice")).getText());
    }

    @Test
    void savesTheInitialCommandAndHowToReachTheFiles() throws Exception {
        press("new-button");
        write("host-name", "cloud");
        write("host-address", "cloud.test");
        write("host-user", "ec2-user");
        assertTrue(Fx.call(() -> field("host-file-shell").isDisabled()), "SFTP does not use a shell");
        write("host-start-command", " sudo su - ");
        run(() -> this.<FileAccess.Protocol>combo("host-protocol").setValue(FileAccess.Protocol.SCP));
        assertFalse(Fx.call(() -> field("host-file-shell").isDisabled()));
        write("host-file-shell", "sudo su -");
        run(() -> {
            pane.applyCss();
            pane.layout();
            ((ScrollPane) pane.lookup(".scroll-pane")).setVvalue(0.6);
            pane.layout();
        });
        Fx.save(Fx.snapshot(pane), "hosts-files");
        press("save-button");
        assertEquals("", error());
        var saved = ProfileStore.open(directory.resolve("profiles.json")).hosts().getFirst();
        assertEquals("sudo su -", saved.startCommand());
        assertEquals(new FileAccess(FileAccess.Protocol.SCP, "sudo su -"), saved.files());

        press("edit-button");
        assertEquals("sudo su -", Fx.call(() -> field("host-start-command").getText()));
        assertEquals("sudo su -", Fx.call(() -> field("host-file-shell").getText()));
        assertEquals(FileAccess.Protocol.SCP, Fx.call(() -> combo("host-protocol").getValue()));
        press("cancel-button");
        press("files-button");
        assertEquals(List.of(saved), withFiles);
        assertEquals(List.of(), opened);
    }

    @Test
    void choosesTheColorsOfAHost() throws Exception {
        var community = ColorSchemes.community();
        var moon = community.stream().filter(scheme -> scheme.hasName("Rose Pine Moon")).findFirst().orElseThrow();
        var mine = new TerminalColors("Il mio", "#111111", "#eeeeee", "#222222", moon.colors());
        customSchemes = List.of(mine);
        press("new-button");
        write("host-name", "web");
        write("host-address", "web.test");
        press("save-button");
        assertNull(store.hosts().getFirst().colors());
        assertFalse(Files.readString(directory.resolve("profiles.json")).contains("colors"),
                "older versions do not know the colors");

        editColors();
        assertEquals("quello generale", schemeName());
        assertTrue(Fx.call(() -> pane.lookup("#host-scheme-clear").isDisabled()));
        assertEquals(3 + community.size(), Fx.call(() -> schemes().getItems().size()));
        assertEquals(mine, Fx.call(() -> schemes().getItems().get(2)));
        write("scheme-search", "rose pine moon");
        // Enter in the search must not save the form.
        run(() -> input.send(field("scheme-search"),
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false)));
        assertEquals("quello generale", schemeName());
        assertEquals(List.of(moon), Fx.call(() -> List.copyOf(schemes().getItems())));
        chooseFirstScheme();
        assertEquals("Rose Pine Moon", schemeName());
        write("scheme-search", "");
        assertNull(store.hosts().getFirst().colors(), "it is saved with the rest of the form");
        press("cancel-button");
        assertNull(store.hosts().getFirst().colors());

        editColors();
        write("scheme-search", "rose pine moon");
        chooseFirstScheme();
        press("save-button");
        assertEquals("", error());
        assertEquals(moon, ProfileStore.open(directory.resolve("profiles.json")).hosts().getFirst().colors());

        // When the form opens, the list shows the scheme in use.
        editColors();
        assertEquals("Rose Pine Moon", schemeName());
        assertEquals(moon, Fx.call(() -> schemes().getSelectionModel().getSelectedItem()));
        assertTrue(Fx.call(() -> pane.lookupAll("#scheme-list .list-cell").stream().map(ListCell.class::cast)
                .anyMatch(cell -> cell.isVisible() && moon.equals(cell.getItem()))), "it must be in sight");
        themes("hosts-colors");
        press("host-scheme-clear");
        assertEquals("quello generale", schemeName());
        assertNull(Fx.call(() -> schemes().getSelectionModel().getSelectedItem()));
        press("save-button");
        assertNull(ProfileStore.open(directory.resolve("profiles.json")).hosts().getFirst().colors());
    }

    /** For example, an imported scheme, or one that the user has deleted. */
    @Test
    void keepsColorsThatAreNotInTheList() throws Exception {
        var unknown = new TerminalColors("Eliminato", "#111111", "#eeeeee", "#222222",
                ColorSchemes.TESSILLA_DARK.colors());
        store.save(new HostProfile(UUID.randomUUID(), "web", "", "web.test", 22, "anna", AuthMethod.AUTO, "", null,
                null, List.of(), true, FileAccess.SFTP, "", unknown));
        run(pane::reload);
        run(() -> list().getSelectionModel().clearAndSelect(0));
        editColors();
        assertEquals("Eliminato", schemeName());
        assertNull(Fx.call(() -> schemes().getSelectionModel().getSelectedItem()));
        press("save-button");
        assertEquals(unknown, store.hosts().getFirst().colors());
    }

    private void editColors() throws Exception {
        press("edit-button");
        run(() -> {
            ((TabPane) pane.lookup(".tab-pane")).getSelectionModel().select(1);
            pane.applyCss();
            pane.layout();
        });
    }

    private void chooseFirstScheme() throws Exception {
        run(() -> {
            schemes().getSelectionModel().clearAndSelect(0);
            input.send(schemes(), new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER,
                    false, false, false, false));
        });
    }

    private String schemeName() throws Exception {
        return Fx.call(() -> ((Label) pane.lookup("#host-scheme")).getText());
    }

    private ListView<?> schemes() {
        return (ListView<?>) pane.lookup("#scheme-list");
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
        run(() -> list().getSelectionModel().clearAndSelect(0));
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

    /** Row of a host in its group, after any section that contains it. Its row must be visible. */
    private int hostRow(String name) throws Exception {
        return Fx.call(() -> pane.lookupAll(".list-cell").stream().map(ListCell.class::cast)
                .filter(cell -> cell.getText() != null && cell.getText().startsWith(name + "   "))
                .mapToInt(ListCell::getIndex).max().orElseThrow());
    }

    private int rows() throws Exception {
        return Fx.call(() -> list().getItems().size());
    }

    private String error() throws Exception {
        return Fx.call(() -> ((Label) pane.lookup("#host-error")).getText());
    }
}
