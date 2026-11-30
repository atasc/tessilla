package app.tessera.profile;

import app.tessera.ssh.AuthMethod;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfileStoreTest {

    @TempDir
    Path directory;

    @Test
    void savesAndReloadsSortedHostsWithPrivatePermissions() throws Exception {
        var file = directory.resolve("config/tessera/profiles.json");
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
        assertEquals(bastion.toSshHost(), reloaded.route(web).jump().orElseThrow());
        assertTrue(reloaded.route(home).jump().isEmpty());
        assertEquals(Path.of(System.getProperty("user.home"), ".ssh/chiave"),
                home.toSshHost().keyFile().orElseThrow());
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.getParent())));
        try (var files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList(), "temporary files left behind");
        }

        var renamed = new HostProfile(home.id(), "archivio", "", "nas.test", 22, "anna", AuthMethod.AUTO, "", null);
        reloaded.save(renamed);
        reloaded.delete(web.id());
        reloaded.delete(bastion.id());
        assertEquals(List.of(renamed), ProfileStore.open(file).hosts());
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
        var chained = new HostProfile(bastion.id(), "bastion", "", "b.test", 22, "anna", AuthMethod.AUTO, "", web.id());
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
                new HostProfile(id, " ", "", "a.test", 22, "anna", AuthMethod.AUTO, "", null));
        assertThrows(IllegalArgumentException.class, () ->
                new HostProfile(id, "a", "", "-x", 22, "anna", AuthMethod.AUTO, "", null));
        assertThrows(IllegalArgumentException.class, () ->
                new HostProfile(id, "a", "", "a.test", 22, "anna", AuthMethod.KEY, "", null));
        assertThrows(IllegalArgumentException.class, () ->
                new HostProfile(id, "a", "", "a.test", 22, "anna", AuthMethod.AUTO, "", id));
    }

    private static HostProfile profile(String name, String group, UUID jump) {
        return new HostProfile(UUID.randomUUID(), name, group, "host.test", 22, "anna",
                AuthMethod.AUTO, "~/.ssh/chiave", jump);
    }
}
