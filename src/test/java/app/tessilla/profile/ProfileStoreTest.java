package app.tessilla.profile;

import app.tessilla.ssh.AuthMethod;
import app.tessilla.ssh.PortForward;
import app.tessilla.ssh.PortForward.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfileStoreTest {

    @TempDir
    Path directory;

    @Test
    void savesColorsAndTellsWhenTheHostsChange() throws Exception {
        var file = directory.resolve("colors.json");
        var store = ProfileStore.open(file);
        var seen = new java.util.ArrayList<Integer>();
        store.setOnChange(() -> seen.add(store.hosts().size()));
        var colors = app.tessilla.terminal.ColorSchemes.TESSILLA_LIGHT;
        var host = new HostProfile(UUID.randomUUID(), "web", "", "web.test", 22, "anna", AuthMethod.AUTO, "",
                null, null, List.of(), true, app.tessilla.files.FileAccess.SFTP, "", colors);
        store.save(host);
        assertEquals(List.of(host), ProfileStore.open(file).hosts());
        assertEquals(colors, ProfileStore.open(file).hosts().getFirst().colors());
        store.delete(host.id());
        assertEquals(List.of(1, 0), seen);

        // A wrong color must not be accepted, as for every other value.
        store.save(host);
        java.nio.file.Files.writeString(file, java.nio.file.Files.readString(file)
                .replace(colors.background(), "rosso"));
        assertThrows(java.io.IOException.class, () -> ProfileStore.open(file));
    }

    @Test
    void savesAndReloadsSortedHostsWithPrivatePermissions() throws Exception {
        var file = directory.resolve("config/tessilla/profiles.json");
        var store = ProfileStore.open(file);
        assertTrue(store.hosts().isEmpty());
        var bastion = profile("bastion", "Lavoro", null);
        var web = profile("Web è", "lavoro", bastion.id());
        var home = profile("nas", "", null);
        for (var profile : List.of(bastion, web, home)) {
            store.save(profile);
        }

        var reloaded = ProfileStore.open(file);
        assertEquals(List.of(home, bastion, web), reloaded.hosts());
        assertEquals(bastion, reloaded.find(web.jump()).orElseThrow());
        assertEquals(Path.of(System.getProperty("user.home"), ".ssh/chiave"),
                home.toSshHost().keyFile().orElseThrow());
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.getParent())));
        try (var files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList(), "temporary files left behind");
        }

        var renamed = new HostProfile(home.id(), "archivio", "", "nas.test", 22, "anna", AuthMethod.AUTO, "", null, null);
        reloaded.save(renamed);
        reloaded.delete(web.id());
        reloaded.delete(bastion.id());
        assertEquals(List.of(renamed), ProfileStore.open(file).hosts());
    }

    /** Files written before credentials existed must keep working. */
    @Test
    void readsHostsSavedBeforeCredentials() throws Exception {
        var file = Files.writeString(directory.resolve("profiles.json"), """
                {
                  "version" : 1,
                  "hosts" : [ {
                    "id" : "7c0f7b3e-6a0e-4d9c-9f34-0d8a6f6d1c11", "name" : "web", "group" : "Lavoro",
                    "host" : "web.test", "port" : 22, "user" : "anna", "auth" : "AUTO",
                    "keyFile" : "", "jump" : null
                  } ]
                }
                """);
        var store = ProfileStore.open(file);
        assertEquals("anna@web.test", store.hosts().getFirst().label());
        assertEquals(List.of(), store.hosts().getFirst().forwards());
        assertTrue(store.hosts().getFirst().reuse());
        assertEquals(app.tessilla.files.FileAccess.SFTP, store.hosts().getFirst().files());
        assertEquals("", store.hosts().getFirst().startCommand());
        store.save(store.hosts().getFirst());
        assertEquals(store.hosts(), ProfileStore.open(file).hosts());
    }

    @Test
    void savesTheSudoPasswordOptionOnlyWhenItIsOff() throws Exception {
        var file = directory.resolve("profiles.json");
        var store = ProfileStore.open(file);
        var on = profile("web", "", null);
        assertTrue(on.offersSudoPassword());
        assertEquals(on, new HostProfile(on.id(), "web", "", "host.test", 22, "anna", AuthMethod.AUTO,
                "~/.ssh/chiave", null, null, List.of(), true, app.tessilla.files.FileAccess.SFTP, "", null, true));
        store.save(on);
        // Older versions can still read the hosts.
        assertFalse(Files.readString(file).contains("sudoPassword"), Files.readString(file));

        var off = new HostProfile(on.id(), "web", "", "host.test", 22, "anna", AuthMethod.AUTO, "~/.ssh/chiave",
                null, null, List.of(), true, app.tessilla.files.FileAccess.SFTP, "", null, false);
        store.save(off);
        var reloaded = ProfileStore.open(file).hosts().getFirst();
        assertEquals(off, reloaded);
        assertFalse(reloaded.offersSudoPassword());
        assertFalse(reloaded.copy("altro").offersSudoPassword());
    }

    @Test
    void savesForwardedPorts() throws Exception {
        var file = directory.resolve("profiles.json");
        var forwards = List.of(
                new PortForward(Kind.LOCAL, "", 8080, "db.test", 5432),
                new PortForward(Kind.DYNAMIC, "127.0.0.1", 1080, null, 0));
        var host = new HostProfile(UUID.randomUUID(), "web", "", "web.test", 22, "anna", AuthMethod.AUTO, "",
                null, null, forwards, false);
        ProfileStore.open(file).save(host);
        assertEquals(List.of(host), ProfileStore.open(file).hosts());
        assertThrows(IllegalArgumentException.class, () -> new HostProfile(UUID.randomUUID(), "web", "",
                "web.test", 22, "anna", AuthMethod.AUTO, "", null, null,
                List.of(forwards.getFirst(), forwards.getFirst()), true));
    }

    @Test
    void hostsWithCredentialsDoNotNeedTheirOwnLogin() throws Exception {
        var store = ProfileStore.open(directory.resolve("profiles.json"));
        var credential = UUID.randomUUID();
        var host = new HostProfile(UUID.randomUUID(), "web", "", "Web.test", 2222, "", AuthMethod.KEY, "",
                null, credential);
        store.save(host);
        store.save(profile("altro", "", null));
        assertEquals(List.of(host), store.usersOf(credential));
        assertEquals("[web.test]:2222", host.label());
        assertThrows(IllegalStateException.class, host::toSshHost);
        assertThrows(IllegalArgumentException.class, () -> new HostProfile(UUID.randomUUID(), "web", "", "-x", 22,
                "", AuthMethod.AUTO, "", null, credential));
    }

    @Test
    void copiesHaveTheirOwnIdAndAnUnusedName() throws Exception {
        var store = ProfileStore.open(directory.resolve("profiles.json"));
        var web = profile("web", "Lavoro", null);
        store.save(web);
        var copy = store.duplicate(web);
        assertEquals("web (copia)", copy.name());
        assertEquals("Lavoro", copy.group());
        assertEquals(List.of(web), store.hosts(), "a copy is not saved by itself");

        store.save(copy);
        assertEquals(2, store.hosts().size(), "the copy must not replace the original");
        var second = store.duplicate(web);
        assertEquals("web (copia 2)", second.name());
        store.save(second);
        assertEquals("web (copia 3)", store.duplicate(copy).name());
        assertEquals("web (copia 3)", store.duplicate(second).name());

        // Other text in parentheses belongs to the name.
        assertEquals("(copia) (copia)", store.duplicate(profile("(copia)", "", null)).name());
        assertEquals("db (test) (copia)", store.duplicate(profile("db (test)", "", null)).name());
        store.save(profile("API (COPIA)", "", null));
        assertEquals("api (copia 2)", store.duplicate(profile("api", "", null)).name());
    }

    @Test
    void protectsJumpHosts() throws Exception {
        var store = ProfileStore.open(directory.resolve("profiles.json"));
        var bastion = profile("bastion", "", null);
        var web = profile("web", "", bastion.id());
        assertThrows(IllegalArgumentException.class, () -> store.save(web));
        store.save(bastion);
        store.save(web);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> store.delete(bastion.id()))
                .getMessage().endsWith("web"));
        assertThrows(IllegalArgumentException.class, () -> store.save(profile("db", "", web.id())));
        var chained = new HostProfile(bastion.id(), "bastion", "", "b.test", 22, "anna", AuthMethod.AUTO, "", web.id(), null);
        assertThrows(IllegalArgumentException.class, () -> store.save(chained));
        assertEquals(List.of(bastion, web), store.hosts());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "null", "{", "{\"version\":2,\"hosts\":[]}", "{\"version\":1}", "{\"version\":1,\"hosts\":[null]}",
            "{\"version\":1,\"hosts\":[]} altro", "{\"version\":1,\"hosts\":[],\"futuro\":true}",
            "{\"version\":1,\"hosts\":[{\"name\":\"x\"}]}"})
    void neverOverwritesFilesItCannotRead(String contents) throws Exception {
        var file = Files.writeString(directory.resolve("profiles.json"), contents);
        assertThrows(IOException.class, () -> ProfileStore.open(file));
        assertEquals(contents, Files.readString(file));
    }

    @Test
    void failedSaveChangesNothingAndLinksAreKept() throws Exception {
        var real = directory.resolve("real");
        Files.createDirectories(real);
        var target = Files.writeString(real.resolve("hosts.json"), "{\"version\":1,\"hosts\":[]}");
        var link = Files.createSymbolicLink(directory.resolve("profiles.json"), target);
        var store = ProfileStore.open(link);
        var first = profile("primo", "", null);
        store.save(first);
        assertTrue(Files.isSymbolicLink(link));
        assertEquals(List.of(first), ProfileStore.open(target).hosts());

        Files.setPosixFilePermissions(real, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            assertThrows(IOException.class, () -> store.save(profile("secondo", "", null)));
        } finally {
            Files.setPosixFilePermissions(real, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        assertEquals(List.of(first), store.hosts());
        assertEquals(List.of(first), ProfileStore.open(link).hosts());
    }

    @Test
    void rejectsInvalidProfiles() {
        var id = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () ->
                new HostProfile(id, " ", "", "a.test", 22, "anna", AuthMethod.AUTO, "", null, null));
        assertThrows(IllegalArgumentException.class, () ->
                new HostProfile(id, "a", "", "-x", 22, "anna", AuthMethod.AUTO, "", null, null));
        assertThrows(IllegalArgumentException.class, () ->
                new HostProfile(id, "a", "", "a.test", 22, "anna", AuthMethod.KEY, "", null, null));
        assertThrows(IllegalArgumentException.class, () ->
                new HostProfile(id, "a", "", "a.test", 22, "anna", AuthMethod.AUTO, "", id, null));
    }

    private static HostProfile profile(String name, String group, UUID jump) {
        return new HostProfile(UUID.randomUUID(), name, group, "host.test", 22, "anna",
                AuthMethod.AUTO, "~/.ssh/chiave", jump, null);
    }
}
