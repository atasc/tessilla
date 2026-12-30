package app.tessilla.profile;

import app.tessilla.files.FileAccess;
import app.tessilla.ssh.*;
import app.tessilla.terminal.SessionCancelled;
import app.tessilla.terminal.SudoPassword;
import app.tessilla.testing.FakePrompts;
import app.tessilla.testing.TestServer;
import app.tessilla.vault.Credential.PasswordCredential;
import app.tessilla.vault.Secret;
import app.tessilla.vault.TestVaults;
import app.tessilla.vault.Vault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class SessionCatalogTest {

  @TempDir
  Path directory;

  private final List<HostProfile> hosts = new ArrayList<>();
  private Vault vault;
  private SessionCatalog catalog;

  @BeforeEach
  void setUp() {
    var environment = new SshEnvironment(
        new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
    vault = TestVaults.at(directory.resolve("vault.json"));
    catalog = new SessionCatalog((_, _) -> null, () -> hosts, new RouteResolver(vault), environment);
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
  void aLayoutReadsTitlesOnceButCreatesIndependentConfirmations() throws Exception {
    var web = profile("web", 22);
    var db = profile("db", 22);
    hosts.addAll(List.of(web, db));
    var reads = new java.util.concurrent.atomic.AtomicInteger();
    var restore = catalog.restorer(() -> {
      reads.incrementAndGet();
      return hosts;
    });
    restore.apply(catalog.local().key());
    restore.apply("ssh:anna@[server.test]:22");
    assertEquals(0, reads.get());
    var first = restore.apply(SessionCatalog.keyOf(web));
    var second = restore.apply(SessionCatalog.keyOf(web));
    assertEquals("db", restore.apply(SessionCatalog.keyOf(db)).title());
    assertEquals(1, reads.get());

    var refuse = new FakePrompts(_ -> Optional.empty());
    assertThrows(SessionCancelled.class, () -> first.open(80, 24, refuse));
    assertThrows(SessionCancelled.class, () -> second.open(80, 24, refuse));
    assertEquals(List.of("Riconnettersi a web?", "Riconnettersi a web?"), refuse.titles());
    hosts.clear();
    assertThrows(SshFailure.class, () -> first.open(80, 24, refuse));
    assertNotEquals("web", catalog.restore(SessionCatalog.keyOf(web)).title());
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

  @Test
  void terminalsTypeTheSavedPasswordForSudoIfTheHostAllowsIt() throws Exception {
    try (var server = new TestServer(TestServer.ecKey(), "segreta").start()) {
      vault.create("principale");
      var login = new PasswordCredential(UUID.randomUUID(), "lavoro", "anna", new Secret("segreta"));
      vault.save(login);
      var offering = withCredential("web", server.port(), login.id(), null);
      var silent = withCredential("db", server.port(), login.id(), false);
      hosts.addAll(List.of(offering, silent));
      assertEquals(Optional.of(new SudoPassword("anna", new Secret("segreta"))),
          catalog.setup(offering.id(), FakePrompts.answering("")).sudoPassword());
      assertEquals(Optional.empty(), catalog.setup(silent.id(), FakePrompts.answering("")).sudoPassword());
      // Only a saved password can be offered.
      var ownLogin = profile("altro", server.port());
      hosts.add(ownLogin);
      assertEquals(Optional.empty(), catalog.setup(ownLogin.id(), FakePrompts.answering("")).sudoPassword());

      try (var session = catalog.saved(offering).open(80, 24, FakePrompts.answering("segreta"))) {
        var screen = new Screen(session);
        session.input().write("sudo\r".getBytes(UTF_8));
        screen.waitFor("Premi Invio per inserire la password salvata");
        session.input().write("\r".getBytes(UTF_8));
        screen.waitFor("sudo:segreta\r\n");
      }
      try (var session = catalog.saved(silent).open(80, 24, FakePrompts.answering("segreta"))) {
        var screen = new Screen(session);
        session.input().write("sudo\r".getBytes(UTF_8));
        screen.waitFor("[sudo] password for anna: ");
        session.input().write("\r".getBytes(UTF_8));
        screen.waitFor("sudo:\r\n");
        assertFalse(screen.text().contains("Premi Invio"), screen.text());
      }
    }
  }

  /**
   * Collects the output of a session.
   */
  private static final class Screen {

    private final StringBuffer text = new StringBuffer();

    Screen(app.tessilla.terminal.TerminalSession session) throws Exception {
      var output = session.output();
      Thread.ofVirtual().start(() -> {
        var buffer = new byte[4096];
        try {
          for (int count = output.read(buffer); count >= 0; count = output.read(buffer)) {
            text.append(new String(buffer, 0, count, UTF_8));
          }
        } catch (java.io.IOException _) {
          // The session was closed.
        }
      });
    }

    String text() {
      return text.toString();
    }

    void waitFor(String expected) throws InterruptedException {
      while (!text.toString().contains(expected)) {
        Thread.sleep(10);
      }
    }
  }

  private static HostProfile withCredential(String name, int port, UUID credential, Boolean sudoPassword) {
    return new HostProfile(UUID.randomUUID(), name, "", "127.0.0.1", port, "", AuthMethod.AUTO, "", null,
        credential, List.of(), true, FileAccess.SFTP, "", null, sudoPassword);
  }

  private static HostProfile profile(String name, int port) {
    return new HostProfile(UUID.randomUUID(), name, "", "127.0.0.1", port, "anna",
        AuthMethod.PASSWORD, "", null, null);
  }
}
