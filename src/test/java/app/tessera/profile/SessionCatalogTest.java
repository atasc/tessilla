package app.tessera.profile;

import app.tessera.ssh.AuthMethod;
import app.tessera.ssh.KnownHosts;
import app.tessera.ssh.SshEnvironment;
import app.tessera.ssh.SshFailure;
import app.tessera.ssh.SshHost;
import app.tessera.terminal.SessionCancelled;
import app.tessera.testing.FakePrompts;
import app.tessera.testing.TestServer;
import app.tessera.vault.TestVaults;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class SessionCatalogTest {

    @TempDir
    Path directory;

    private final List<HostProfile> hosts = new ArrayList<>();
    private SessionCatalog catalog;

    @BeforeEach
    void setUp() {
        var environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
        catalog = new SessionCatalog((_, _) -> null, () -> hosts,
                new RouteResolver(TestVaults.at(directory.resolve("vault.json"))), environment);
    }

    @Test
    void keysCreateTheSameSessionsWithoutSecrets() {
        var profile = profile("web", 22);
        hosts.add(profile);
        var saved = catalog.saved(profile);
        assertFalse(saved.key().contains("anna") || saved.key().contains("127.0.0.1"), saved.key());
        assertEquals("web", catalog.restore(saved.key()).title());
        for (var address : List.of("anna@server.test", "anna@server.test:2222", "anna@[fe80::1]:2200", "anna@[::1]")) {
            var quick = catalog.quick(SshHost.parse(address, ""));
            var restored = catalog.restore(quick.key());
            assertEquals(quick.key(), restored.key());
            assertEquals(quick.title(), restored.title());
            assertEquals("Riconnetti", restored.restartLabel());
        }
        assertEquals(catalog.local().key(), catalog.restore(catalog.local().key()).key());
        for (var wrong : List.of("", "other", "host:x", "ssh:", "ssh:a b")) {
            assertThrows(IllegalArgumentException.class, () -> catalog.restore(wrong), wrong);
        }
    }

    @Test
    void restoredHostsAskOnceBeforeConnecting() throws Exception {
        try (var server = new TestServer(TestServer.ecKey(), "segreta").start()) {
            var profile = profile("web", server.port());
            hosts.add(profile);
            var restored = catalog.restore(catalog.saved(profile).key());

            var refuse = new FakePrompts(_ -> Optional.empty());
            assertThrows(SessionCancelled.class, () -> restored.open(80, 24, refuse));
            assertEquals(List.of("Riconnettersi a web?"), refuse.titles());
            assertTrue(server.server.getActiveSessions().isEmpty());

            // Pressing "Riconnetti" is already a confirmation.
            var accept = FakePrompts.answering("segreta");
            try (var session = restored.open(80, 24, accept)) {
                assertTrue(session.busy());
            }
            assertFalse(accept.titles().contains("Riconnettersi a web?"), accept.titles().toString());

            hosts.clear();
            assertTrue(assertThrows(SshFailure.class, () -> restored.open(80, 24, accept))
                    .getMessage().contains("non è più"));
        }
    }

    private static HostProfile profile(String name, int port) {
        return new HostProfile(UUID.randomUUID(), name, "", "127.0.0.1", port, "anna",
                AuthMethod.PASSWORD, "", null, null);
    }
}
