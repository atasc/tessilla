package app.tessera.ui;

import app.tessera.profile.HostProfile;
import app.tessera.profile.HostShortcuts;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import static app.tessera.i18n.Texts.tr;

/**
 * The saved hosts beside the tabs: one click connects to one of them, without opening the list of
 * the connections. The hosts are read again every time, so a change is there at once.
 */
public final class ConnectionsMenu {

    /** Where the saved hosts come from. */
    @FunctionalInterface
    public interface Hosts {
        List<HostProfile> load() throws IOException;
    }

    private final Hosts hosts;
    private final HostShortcuts shortcuts;
    private final Consumer<HostProfile> onOpen;
    private final Runnable onAll;
    private final Consumer<String> onProblem;

    /**
     * @param onOpen    opens a connection to the host in this window
     * @param onAll     shows the whole list of the connections
     * @param onProblem tells that the hosts could not be read, with the message of the failure
     */
    public ConnectionsMenu(Hosts hosts, HostShortcuts shortcuts, Consumer<HostProfile> onOpen,
                           Runnable onAll, Consumer<String> onProblem) {
        this.hosts = hosts;
        this.shortcuts = shortcuts;
        this.onOpen = onOpen;
        this.onAll = onAll;
        this.onProblem = onProblem;
    }

    /** The hosts to choose from: the recent and the favorite ones first, then all of them by group. */
    public List<MenuItem> items() {
        List<HostProfile> all;
        try {
            all = hosts.load();
        } catch (IOException e) {
            return List.of(item(tr("connectionsMenu.unavailable"), FontAwesomeSolid.EXCLAMATION_TRIANGLE,
                    () -> onProblem.accept(e.getMessage())));
        }
        var items = new ArrayList<MenuItem>();
        section(items, all, shortcuts.recent(all), FontAwesomeSolid.HISTORY);
        section(items, all, shortcuts.favorites(all), FontAwesomeSolid.STAR);
        if (all.isEmpty()) {
            var none = new MenuItem(tr("connectionsMenu.none"));
            none.setDisable(true);
            items.add(none);
        }
        // The hosts are sorted by group, like in the list.
        var groups = new LinkedHashMap<String, List<HostProfile>>();
        all.forEach(host -> groups
                .computeIfAbsent(host.group().toLowerCase(Locale.ROOT), _ -> new ArrayList<>()).add(host));
        for (var group : groups.values()) {
            var name = group.getFirst().group();
            if (name.isEmpty()) {
                group.forEach(host -> items.add(host(all, host, FontAwesomeSolid.SERVER)));
            } else {
                var submenu = new Menu(name, Icons.icon(FontAwesomeSolid.FOLDER));
                submenu.setMnemonicParsing(false);
                group.forEach(host -> submenu.getItems().add(host(all, host, FontAwesomeSolid.SERVER)));
                items.add(submenu);
            }
        }
        items.add(new SeparatorMenuItem());
        items.add(item(tr("connectionsMenu.all"), FontAwesomeSolid.LIST, onAll));
        return items;
    }

    private void section(List<MenuItem> items, List<HostProfile> all, List<HostProfile> hosts, Ikon icon) {
        hosts.forEach(host -> items.add(host(all, host, icon)));
        if (!hosts.isEmpty()) {
            items.add(new SeparatorMenuItem());
        }
    }

    /** Connecting from here also puts the host among the recent ones, like the list does. */
    private MenuItem host(List<HostProfile> all, HostProfile host, Ikon icon) {
        var name = host.name().isBlank() ? host.label() : host.name();
        return item(name, icon, () -> {
            shortcuts.opened(List.of(host), all);
            onOpen.accept(host);
        });
    }

    private static MenuItem item(String text, Ikon icon, Runnable action) {
        var item = new MenuItem(text, Icons.icon(icon));
        // Names come from the user: an underscore must not become a shortcut.
        item.setMnemonicParsing(false);
        item.setOnAction(_ -> action.run());
        return item;
    }
}
