package app.tessilla.profile;

import app.tessilla.ssh.AuthMethod;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HostShortcutsTest {

    @TempDir
    Path directory;

    private final List<HostProfile> hosts = IntStream.range(0, 8).mapToObj(index -> new HostProfile(
            UUID.randomUUID(), "h" + index, "", "h" + index + ".test", 22, "anna", AuthMethod.AUTO, "", null, null))
            .toList();

    private HostShortcuts open() {
        return new HostShortcuts(directory.resolve("state/recent-hosts.json"),
                directory.resolve("config/favorite-hosts.json"));
    }

    private List<String> names(List<HostProfile> profiles) {
        return profiles.stream().map(HostProfile::name).toList();
    }

    @Test
    void showsTheLastFiveOpenedHostsAndForgetsDeletedOnes() {
        var shortcuts = open();
        assertEquals(List.of(), shortcuts.recent(hosts));
        shortcuts.opened(List.of(hosts.get(0)), hosts);
        shortcuts.opened(List.of(hosts.get(1), hosts.get(2)), hosts);
        assertEquals(List.of("h1", "h2", "h0"), names(shortcuts.recent(hosts)), "several at once keep their order");
        shortcuts.opened(List.of(hosts.get(0)), hosts);
        assertEquals(List.of("h0", "h1", "h2"), names(shortcuts.recent(hosts)), "opened again, so first");
        for (int index = 3; index < 8; index++) {
            shortcuts.opened(List.of(hosts.get(index)), hosts);
        }
        assertEquals(List.of("h7", "h6", "h5", "h4", "h3"), names(open().recent(hosts)), "saved, and only five");

        // A deleted host leaves its place to the next one, also after a restart.
        var remaining = hosts.stream().filter(host -> !host.name().equals("h6")).toList();
        assertEquals(List.of("h7", "h5", "h4", "h3", "h0"), names(open().recent(remaining)));
        shortcuts.opened(List.of(hosts.get(2)), remaining);
        assertEquals(List.of("h2", "h7", "h5", "h4", "h3"), names(open().recent(hosts)), "h6 was forgotten");
    }

    @Test
    void savesFavoritesInTheOrderOfTheHosts() throws Exception {
        var shortcuts = open();
        shortcuts.setFavorite(hosts.get(5).id(), true, hosts);
        shortcuts.setFavorite(hosts.get(1).id(), true, hosts);
        assertTrue(shortcuts.isFavorite(hosts.get(5).id()));
        assertFalse(shortcuts.isFavorite(hosts.get(0).id()));
        assertEquals(List.of("h1", "h5"), names(open().favorites(hosts)));

        shortcuts.setFavorite(hosts.get(5).id(), false, hosts);
        assertEquals(List.of("h1"), names(open().favorites(hosts)));
        assertEquals(List.of(), open().recent(hosts), "favorites are not recent hosts");
    }

    @Test
    void forgetsDeletedFavoritesAtTheNextChange() throws Exception {
        var shortcuts = open();
        shortcuts.setFavorite(hosts.get(0).id(), true, hosts);
        var remaining = hosts.subList(1, hosts.size());
        assertEquals(List.of(), open().favorites(remaining));
        shortcuts.setFavorite(hosts.get(1).id(), true, remaining);
        assertFalse(open().isFavorite(hosts.get(0).id()));
    }

    @Test
    void aFavoriteThatCannotBeSavedIsNotShown() throws Exception {
        var blocked = Files.writeString(directory.resolve("file"), "");
        var shortcuts = new HostShortcuts(blocked.resolve("recent.json"), blocked.resolve("favorites.json"));
        assertThrows(IOException.class, () -> shortcuts.setFavorite(hosts.get(0).id(), true, hosts));
        assertFalse(shortcuts.isFavorite(hosts.get(0).id()));
        // The recent hosts only save time, so they work until the end.
        shortcuts.opened(List.of(hosts.get(0)), hosts);
        assertEquals(List.of("h0"), names(shortcuts.recent(hosts)));
        assertEquals("", Files.readString(blocked));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "{", "{}", "{\"version\":2,\"hosts\":[]}", "{\"version\":1}",
            "{\"version\":1,\"hosts\":[null]}", "{\"version\":1,\"hosts\":[\"lan\"]}"})
    void keepsACopyOfDamagedFavorites(String contents) throws Exception {
        var favorites = Files.writeString(Files.createDirectories(directory.resolve("config"))
                .resolve("favorite-hosts.json"), contents);
        var recent = Files.writeString(Files.createDirectories(directory.resolve("state"))
                .resolve("recent-hosts.json"), contents);
        var shortcuts = open();
        assertEquals(List.of(), shortcuts.favorites(hosts));
        assertEquals(List.of(), shortcuts.recent(hosts));
        assertEquals(contents, Files.readString(directory.resolve("config/favorite-hosts.json.damaged")));
        assertFalse(Files.exists(directory.resolve("state/recent-hosts.json.damaged")), "they only save time");

        shortcuts.setFavorite(hosts.get(0).id(), true, hosts);
        shortcuts.opened(List.of(hosts.get(1)), hosts);
        assertEquals(List.of("h0"), names(open().favorites(hosts)));
        assertEquals(List.of("h1"), names(open().recent(hosts)));
        assertEquals(contents, Files.readString(directory.resolve("config/favorite-hosts.json.damaged")));
        assertTrue(Files.exists(favorites) && Files.exists(recent));
    }
}
