package app.tessilla.profile;

import app.tessilla.ssh.AuthMethod;
import app.tessilla.ssh.SshFailure;
import app.tessilla.ssh.SshRoute;
import app.tessilla.testing.FakePrompts;
import app.tessilla.testing.Fx;
import app.tessilla.vault.Credential.KeyCredential;
import app.tessilla.vault.FakeFingerprintReader;
import app.tessilla.vault.FingerprintReader.Result;
import app.tessilla.vault.QuickUnlock;
import app.tessilla.vault.Credential.PasswordCredential;
import app.tessilla.vault.Secret;
import app.tessilla.vault.TestVaults;
import app.tessilla.vault.Vault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class RouteResolverTest {

    private static final String PASSWORD = "password-principale";

    private final PasswordCredential login =
            new PasswordCredential(UUID.randomUUID(), "login", "marco", new Secret("segreta"));
    private final KeyCredential key =
            new KeyCredential(UUID.randomUUID(), "chiave", "root", "~/chiave", new Secret("passphrase"));

    @TempDir
    Path directory;

    private Vault vault;
    private RouteResolver resolver;

    @BeforeEach
    void setUp() throws Exception {
        vault = TestVaults.at(directory.resolve("vault.json"));
        resolver = new RouteResolver(vault);
        vault.create(PASSWORD);
        vault.save(login);
        vault.save(key);
    }

    @Test
    void givesEachHostItsOwnCredential() throws Exception {
        var prompts = FakePrompts.answering("no");
        var route = resolver.resolve(host(login.id()), Optional.of(host(key.id())), prompts);
        assertEquals("marco", route.destination().user());
        assertEquals(AuthMethod.PASSWORD, route.destination().auth());
        assertEquals(login.password(), route.destination().secret().orElseThrow());
        var jump = route.jump().orElseThrow();
        assertEquals("root", jump.user());
        assertEquals(Path.of(System.getProperty("user.home"), "chiave"), jump.keyFile().orElseThrow());
        assertEquals(key.passphrase(), jump.secret().orElseThrow());

        vault.save(new PasswordCredential(login.id(), "login", "luca", new Secret("nuova")));
        assertEquals("luca", resolver.resolve(host(login.id()), Optional.empty(), prompts).destination().user());
        vault.delete(login.id());
        assertTrue(assertThrows(SshFailure.class, () -> resolver.resolve(host(login.id()), Optional.empty(), prompts))
                .getMessage().contains("non esiste più"));
        assertTrue(prompts.asked.isEmpty());
    }

    @Test
    void asksForTheMasterPasswordOnlyWhenNeeded() throws Exception {
        vault.lock();
        var none = FakePrompts.answering("no");
        assertEquals("anna", resolver.resolve(host(null), Optional.of(host(null)), none).destination().user());
        assertTrue(none.asked.isEmpty());

        var attempts = new AtomicInteger();
        var prompts = new FakePrompts(_ -> Optional.of(
                List.of(attempts.incrementAndGet() < 3 ? "sbagliata" : PASSWORD)));
        resolver.resolve(host(null), Optional.of(host(key.id())), prompts);
        assertEquals(3, prompts.asked.size());
        assertTrue(prompts.asked.getLast().message().startsWith("Password errata"));

        vault.lock();
        var wrong = FakePrompts.answering("sbagliata");
        assertThrows(SshFailure.class, () -> resolver.resolve(host(login.id()), Optional.empty(), wrong));
        assertEquals(3, wrong.asked.size());
        var refused = new FakePrompts(_ -> Optional.empty());
        assertEquals("Connessione annullata", assertThrows(SshFailure.class, () ->
                resolver.resolve(host(login.id()), Optional.empty(), refused)).getMessage());

        var missing = new RouteResolver(TestVaults.at(directory.resolve("missing.json")));
        assertTrue(assertThrows(SshFailure.class, () ->
                missing.resolve(host(login.id()), Optional.empty(), none)).getMessage().contains("non esiste"));
    }

    @Test
    void unlockingOnceSatisfiesEveryWaitingPane() throws Exception {
        vault.lock();
        var first = new FakePrompts(_ -> null);
        var second = new FakePrompts(_ -> null);
        var routes = List.of(resolveLater(first), resolveLater(second));
        assertTrue(Fx.waitUntil(() -> first.results.size() == 1 && second.results.size() == 1, 5_000));
        vault.unlock(PASSWORD);
        for (var route : routes) {
            assertEquals("marco", route.join().destination().user());
        }
        assertTrue(first.results.getFirst().isCancelled());
        assertTrue(second.results.getFirst().isCancelled());
    }

    @Test
    void aFingerAnswersTheQuestionForThePassword() throws Exception {
        var reader = new FakeFingerprintReader();
        var quick = new QuickUnlock(vault, reader, null);
        resolver = new RouteResolver(vault, quick);
        vault.lock();
        // Without a key kept in memory, only the password is asked.
        var usual = FakePrompts.answering(PASSWORD);
        resolver.resolve(host(login.id()), Optional.empty(), usual);
        assertEquals("", usual.asked.getFirst().finger());
        assertEquals(0, reader.verified.get());

        quick.setEnabled(true);
        vault.lock();
        var prompts = new FakePrompts(_ -> null);
        var route = resolveLater(prompts);
        assertTrue(Fx.waitUntil(() -> prompts.results.size() == 1 && reader.waiting.get() == 1, 5_000));
        assertEquals("Oppure appoggia il dito sul lettore di impronte.", prompts.asked.getFirst().finger());
        assertTrue(prompts.asked.getFirst().message().endsWith("nel vault."), prompts.asked.getFirst().message());
        reader.touch(Result.MATCH);
        assertEquals("marco", route.join().destination().user());
        assertTrue(prompts.results.getFirst().isCancelled());
        assertEquals(1, reader.verified.get());

        // Without the reader, the question does not mention it.
        reader.ready = false;
        vault.lock();
        var unplugged = FakePrompts.answering(PASSWORD);
        resolver.resolve(host(login.id()), Optional.empty(), unplugged);
        assertEquals("", unplugged.asked.getFirst().finger());
        assertEquals(1, reader.verified.get());
    }

    @Test
    void interruptingRemovesThePrompt() throws Exception {
        vault.lock();
        var prompts = new FakePrompts(_ -> null);
        var thread = Thread.ofPlatform().start(() ->
                assertThrows(SshFailure.class, () -> resolver.resolve(host(login.id()), Optional.empty(), prompts)));
        assertTrue(Fx.waitUntil(() -> prompts.results.size() == 1, 5_000));
        thread.interrupt();
        assertTrue(thread.join(Duration.ofSeconds(5)));
        assertTrue(prompts.results.getFirst().isCancelled());
    }

    private CompletableFuture<SshRoute> resolveLater(FakePrompts prompts) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return resolver.resolve(host(login.id()), Optional.empty(), prompts);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    private static HostProfile host(UUID credential) {
        return new HostProfile(UUID.randomUUID(), "host", "", "host.test", 22, "anna", AuthMethod.AUTO, "",
                null, credential);
    }
}
