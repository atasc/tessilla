package app.tessilla.ui;

import app.tessilla.profile.HostProfile;
import app.tessilla.profile.HostShortcuts;
import app.tessilla.ssh.AuthMethod;
import app.tessilla.testing.Fx;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The menu beside the tabs, which connects to a saved host without opening the list. */
class ConnectionsMenuTest {

    @TempDir
    Path directory;

    private final List<HostProfile> hosts = new ArrayList<>();
    private final List<String> opened = new ArrayList<>();
    private final List<String> problems = new ArrayList<>();
    private boolean all;
    private HostShortcuts shortcuts;
    private ConnectionsMenu menu;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() {
        shortcuts = new HostShortcuts(directory.resolve("recent-hosts.json"),
                directory.resolve("favorite-hosts.json"));
        menu = new ConnectionsMenu(() -> List.copyOf(hosts), shortcuts,
                profile -> opened.add(profile.name()), () -> all = true, problems::add);
    }

    @Test
    void showsTheHostsByGroupAndOpensOne() throws Exception {
        var web = host("web", "");
        host("db", "Produzione");
        host("backup", "Produzione");
        var items = Fx.call(menu::items);

        assertEquals(List.of("web", "Produzione", "", "Tutte le connessioni…"), texts(items));
        assertEquals(List.of("db", "backup"), texts(((Menu) items.get(1)).getItems()));

        Fx.call(() -> fire(items, "web"));
        assertEquals(List.of("web"), opened);
        // Connecting from the menu also makes the host a recent one.
        assertEquals(List.of(web), shortcuts.recent(hosts));
    }

    @Test
    void putsTheRecentAndTheFavoriteHostsFirst() throws Exception {
        host("alfa", "");
        var beta = host("beta", "Gruppo");
        shortcuts.opened(List.of(beta), hosts);
        shortcuts.setFavorite(host("gamma", "Gruppo").id(), true, hosts);

        // The recent one, the favorite one, then every host, each section with its separator.
        assertEquals(List.of("beta", "", "gamma", "", "alfa", "Gruppo", "", "Tutte le connessioni…"),
                texts(Fx.call(menu::items)));
    }

    @Test
    void offersTheListWhenThereIsNoHostOrItCannotBeRead() throws Exception {
        var items = Fx.call(menu::items);
        assertEquals(List.of("Nessuna connessione salvata", "", "Tutte le connessioni…"), texts(items));
        assertTrue(items.getFirst().isDisable());
        Fx.call(() -> fire(items, "Tutte le connessioni…"));
        assertTrue(all);

        var broken = new ConnectionsMenu(() -> {
            throw new IOException("file rotto");
        }, shortcuts, profile -> opened.add(profile.name()), () -> all = true, problems::add);
        var failed = Fx.call(broken::items);
        assertEquals(List.of("Le connessioni non si possono leggere"), texts(failed));
        Fx.call(() -> fire(failed, "Le connessioni non si possono leggere"));
        assertEquals(List.of("file rotto"), problems);
        assertTrue(opened.isEmpty());
        assertFalse(failed.getFirst().isDisable(), "the item must tell what the problem is");
    }

    /** A separator has no text. */
    private static List<String> texts(List<MenuItem> items) {
        return items.stream().map(item -> item instanceof SeparatorMenuItem ? "" : item.getText()).toList();
    }

    private static Object fire(List<MenuItem> items, String text) {
        items.stream().filter(item -> text.equals(item.getText())).findFirst().orElseThrow().fire();
        return null;
    }

    private HostProfile host(String name, String group) {
        var profile = new HostProfile(UUID.randomUUID(), name, group, name + ".test", 22, "anna",
                AuthMethod.AUTO, "", null, null);
        hosts.add(profile);
        return profile;
    }
}
