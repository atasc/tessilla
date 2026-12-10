package app.tessilla.ssh;

import app.tessilla.testing.FakePrompts;
import app.tessilla.testing.Fx;
import app.tessilla.testing.TestServer;
import app.tessilla.vault.Secret;
import org.apache.sshd.common.config.keys.AuthorizedKeyEntry;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.config.keys.PublicKeyEntryResolver;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.common.session.Session;
import org.apache.sshd.common.session.SessionListener;
import org.apache.sshd.server.auth.keyboard.InteractiveChallenge;
import org.apache.sshd.server.auth.keyboard.KeyboardInteractiveAuthenticator;
import org.apache.sshd.server.auth.pubkey.PublickeyAuthenticator;
import org.apache.sshd.server.session.ServerSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class SshTerminalTest {

    @TempDir
    Path directory;

    private KnownHosts knownHosts;
    private final List<AutoCloseable> resources = new ArrayList<>();

    @BeforeEach
    void setUp() {
        knownHosts = new KnownHosts(directory.resolve("known_hosts"), List.of());
    }

    @AfterEach
    void tearDown() throws Exception {
        for (var resource : resources.reversed()) {
            resource.close();
        }
        assertTrue(Fx.waitUntil(() -> Thread.getAllStackTraces().keySet().stream()
                .noneMatch(thread -> thread.getName().startsWith("ssh-close")), 10_000), "a connection did not close");
    }

    @Test
    void asksToTrustTheHostThenForThePasswordAndRunsAShell() throws Exception {
        var server = server("giusta");
        var prompts = new FakePrompts(prompt -> Optional.of(prompt.fields().isEmpty() ? List.of()
                : List.of(prompt.message().contains("errata") ? "giusta" : "sbagliata")));
        var terminal = open(host(server, AuthMethod.PASSWORD), prompts);

        assertEquals(3, prompts.asked.size(), prompts.titles().toString());
        assertTrue(prompts.titles().getFirst().startsWith("Host sconosciuto"));
        assertTrue(prompts.asked.getFirst().message().contains("SHA256:"));
        assertEquals(List.of("sbagliata", "giusta"), server.passwords);
        assertEquals("", prompts.asked.get(1).message(), "there is no saved password to blame");
        assertEquals("Password errata, riprova.", prompts.asked.get(2).message());

        var output = new Output(terminal);
        output.await("[xterm-256color 90x30]");
        send(terminal, "città\r");
        output.await("echo:");
        terminal.resize(120, 40, 1_000, 800);
        output.await("120x40]");
        assertTrue(terminal.busy());
        send(terminal, "exit 7\r");
        output.awaitEnd();
        assertEquals(7, terminal.exitCode().orElseThrow());
        assertTrue(Fx.waitUntil(() -> !terminal.busy(), 5_000));

        var again = FakePrompts.answering("giusta");
        open(host(server, AuthMethod.PASSWORD), again);
        assertEquals(1, again.asked.size(), "the host must be trusted now");
    }

    @Test
    void neverSendsCredentialsToAnUntrustedOrChangedHost() throws Exception {
        var server = server("segreta");
        var refuse = new FakePrompts(_ -> Optional.empty());
        assertEquals("Connessione annullata", failure(host(server, AuthMethod.PASSWORD), refuse));
        assertEquals(1, refuse.asked.size());
        assertFalse(Files.exists(knownHosts.userFile()));

        knownHosts.add(host(server, AuthMethod.PASSWORD), TestServer.ecKey().getPublic());
        var before = Files.readString(knownHosts.userFile());
        var prompts = FakePrompts.answering("segreta");
        assertTrue(failure(host(server, AuthMethod.PASSWORD), prompts).startsWith("CHIAVE DELL'HOST CAMBIATA"));
        assertEquals(3, prompts.asked.size(), "a wrong fingerprint can be corrected");
        assertTrue(prompts.titles().stream().allMatch(title -> title.startsWith("Chiave cambiata")));
        assertFalse(prompts.asked.getFirst().message().contains("NON COINCIDE"));
        assertTrue(prompts.asked.getLast().message().startsWith("L'IMPRONTA NON COINCIDE"));

        // Refusing is not the end of the story: the pane must say that the key has changed.
        var refuseChange = new FakePrompts(_ -> Optional.empty());
        assertTrue(failure(host(server, AuthMethod.PASSWORD), refuseChange).startsWith("CHIAVE DELL'HOST CAMBIATA"));
        assertEquals(1, refuseChange.asked.size());
        assertEquals(before, Files.readString(knownHosts.userFile()));
        assertFalse(Files.exists(knownHosts.backupFile()));
        assertTrue(server.passwords.isEmpty());
    }

    @Test
    void replacesAChangedKeyOnlyAfterTheUserChecksIt() throws Exception {
        var ec = TestServer.ecKey();
        var server = register(new TestServer(ec, "segreta"));
        // The server also has another key, which the user has not checked.
        server.server.setKeyPairProvider(KeyPairProvider.wrap(ec, TestServer.rsaKey()));
        server.start();
        var host = host(server, AuthMethod.PASSWORD);
        var old = TestServer.ecKey().getPublic();
        knownHosts.add(host, old);
        var fingerprint = HostKeyChanged.fingerprint(ec.getPublic());
        var connected = new ArrayList<Boolean>();
        var prompts = new FakePrompts(prompt -> {
            if (!prompt.title().startsWith("Chiave cambiata")) {
                return Optional.of(List.of("segreta"));
            }
            // The check can take minutes, and servers close the connections that do not log in.
            connected.add(!waitUntilClosed(server));
            return Optional.of(List.of("256 " + fingerprint + " root@server (ECDSA)"));
        });
        new Output(open(host, prompts)).await("90x30]");

        assertEquals(List.of(false), connected, "the connection must be closed while the user checks the key");
        assertEquals(2, prompts.asked.size(), prompts.titles().toString());
        var review = prompts.asked.getFirst();
        assertTrue(review.message().contains(HostKeyChanged.fingerprint(old)));
        assertTrue(review.message().contains(fingerprint));
        assertTrue(review.command().endsWith("ssh_host_ecdsa_key.pub"), review.command());
        assertEquals(List.of(ec.getPublic()), knownHosts.keys(host));
        assertTrue(Files.readString(knownHosts.backupFile()).contains(PublicKeyEntry.toString(old)));
        assertEquals(List.of("segreta"), server.passwords);

        var again = FakePrompts.answering("segreta");
        open(host, again);
        assertEquals(1, again.asked.size(), "the new key must be trusted now");
    }

    /** Without its own check, a missing entry would make the host look new, and one click would be enough. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void acceptsOnlyTheCheckedKeyWhenItConnectsAgain(boolean deleteFile) throws Exception {
        var checked = TestServer.ecKey();
        var server = register(new TestServer(checked, "segreta")).start();
        var host = host(server, AuthMethod.PASSWORD);
        knownHosts.add(host, TestServer.ecKey().getPublic());
        var attacker = KeyPairProvider.wrap(TestServer.ecKey());
        var sessions = new AtomicInteger();
        server.server.addSessionListener(new SessionListener() {
            @Override
            public void sessionCreated(Session session) {
                if (sessions.incrementAndGet() == 2) {
                    server.server.setKeyPairProvider(attacker);
                    ((ServerSession) session).setKeyPairProvider(attacker);
                    if (deleteFile) {
                        try {
                            Files.delete(knownHosts.userFile());
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    }
                }
            }
        });
        var prompts = new FakePrompts(prompt -> Optional.of(prompt.fields().isEmpty() ? List.of()
                : List.of(HostKeyChanged.fingerprint(checked.getPublic()))));

        assertTrue(failure(host, prompts).startsWith("CHIAVE DELL'HOST CAMBIATA"));
        assertEquals(2, sessions.get());
        assertEquals(1, prompts.asked.size(), prompts.titles().toString());
        assertTrue(server.passwords.isEmpty());
    }

    @Test
    void revokedAndSharedKeysCannotBeReplaced() throws Exception {
        var key = TestServer.ecKey();
        var server = register(new TestServer(key, "segreta")).start();
        var host = host(server, AuthMethod.PASSWORD);
        var old = PublicKeyEntry.toString(TestServer.ecKey().getPublic());
        var prompts = FakePrompts.answering(HostKeyChanged.fingerprint(key.getPublic()));
        for (var contents : List.of(
                host.address() + " " + old + "\n@revoked * " + PublicKeyEntry.toString(key.getPublic()) + "\n",
                "[127.0.0.*]:" + host.port() + " " + old + "\n")) {
            Files.writeString(knownHosts.userFile(), contents);
            var problem = failure(host, prompts);
            assertTrue(contents.contains("revoked") ? problem.startsWith("CHIAVE DELL'HOST REVOCATA")
                    : problem.startsWith("CHIAVE DELL'HOST CAMBIATA") && problem.contains("altri host"), problem);
            assertEquals(contents, Files.readString(knownHosts.userFile()));
        }
        assertEquals(List.of(), prompts.asked);
        assertTrue(server.passwords.isEmpty());
    }

    private static boolean waitUntilClosed(TestServer server) {
        try {
            return Fx.waitUntil(() -> server.server.getActiveSessions().isEmpty(), 5_000);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void answersKeyboardInteractiveStepsWithCleanedText() throws Exception {
        var server = register(new TestServer(TestServer.ecKey(), null));
        server.server.setPasswordAuthenticator(null);
        server.server.setKeyboardInteractiveAuthenticator(challenge("123456"));
        server.start();
        var prompts = new FakePrompts(prompt -> Optional.of(
                prompt.fields().isEmpty() ? List.of() : List.of("anna", "123456")));
        open(host(server, AuthMethod.AUTO), prompts);

        var prompt = prompts.asked.getLast();
        assertEquals("Messaggio del server:\nVerifica\nCodice [31mdal telefono", prompt.message());
        assertFalse(prompt.fields().get(0).secret());
        assertTrue(prompt.fields().get(1).secret());
    }

    @Test
    void combinesKeyAndCodeWhenTheServerRequiresBoth() throws Exception {
        var key = keygen("mfa", "ed25519", "");
        var server = register(new TestServer(TestServer.ecKey(), null));
        server.server.setPasswordAuthenticator(null);
        server.server.setPublickeyAuthenticator(accept(key));
        server.server.setKeyboardInteractiveAuthenticator(challenge("123456"));
        server.requireMethods("publickey,keyboard-interactive");
        server.start();
        var prompts = new FakePrompts(prompt -> Optional.of(
                prompt.fields().isEmpty() ? List.of() : List.of("anna", "123456")));
        open(host(server, AuthMethod.AUTO, key), prompts);
        assertEquals(2, prompts.asked.size());
    }

    @Test
    void unlocksEncryptedKeysAndExplainsProblems() throws Exception {
        for (var type : List.of("ed25519", "ecdsa", "rsa")) {
            var key = keygen("locked-" + type, type, "prova-123");
            var server = keyServer(key);
            var prompts = new FakePrompts(prompt -> Optional.of(prompt.fields().isEmpty() ? List.of()
                    : List.of(prompt.message().contains("errata") ? "prova-123" : "no")));
            open(host(server, AuthMethod.KEY, key), prompts);
            assertEquals(3, prompts.asked.size(), type);
        }

        var key = keygen("locked", "ed25519", "prova-123");
        var server = keyServer(key);
        var host = host(server, AuthMethod.KEY, key);
        assertEquals("Passphrase errata per la chiave " + key, failure(host, FakePrompts.answering("no")));
        assertTrue(failure(host(server, AuthMethod.KEY, directory.resolve("assente")), FakePrompts.answering("no"))
                .startsWith("Impossibile leggere la chiave"));
        var text = Files.writeString(directory.resolve("testo"), "non sono una chiave");
        assertTrue(failure(host(server, AuthMethod.KEY, text), FakePrompts.answering("no")).contains("testo"));
        var other = keygen("other", "ed25519", "");
        assertTrue(failure(host(server, AuthMethod.KEY, other), FakePrompts.answering("no"))
                .startsWith("Accesso rifiutato"));
    }

    @Test
    void usesTheAgentBeforeAskingForAPassphrase() throws Exception {
        var agentKey = keygen("agent", "ed25519", "");
        var locked = keygen("locked", "ed25519", "prova-123");
        var socket = startAgent(agentKey);
        var server = keyServer(agentKey);
        var environment = new SshEnvironment(knownHosts, Optional.of(socket), List.of());

        var automatic = FakePrompts.answering("no");
        open(SshRoute.direct(host(server, AuthMethod.AUTO, locked)), environment, automatic);
        assertEquals(1, automatic.asked.size(), automatic.titles().toString());
        open(SshRoute.direct(host(server, AuthMethod.AGENT)), environment, automatic);
        assertEquals(1, automatic.asked.size());

        // A chosen method must not fall back to another one.
        var passwordOnly = server("segreta");
        var prompts = FakePrompts.answering("segreta");
        assertThrows(SshFailure.class, () ->
                open(SshRoute.direct(host(passwordOnly, AuthMethod.AGENT)), environment, prompts));
        assertTrue(passwordOnly.passwords.isEmpty());
        assertTrue(failure(host(server, AuthMethod.AGENT), automatic).startsWith("Nessun agent SSH attivo"));
    }

    @Test
    void automaticModeUsesDefaultKeysAndSkipsLockedOnes() throws Exception {
        var locked = keygen("id_locked", "ed25519", "prova-123");
        var plain = keygen("id_plain", "ecdsa", "");
        var server = keyServer(plain);
        var environment = new SshEnvironment(knownHosts, Optional.empty(),
                List.of(directory.resolve("missing"), locked, plain));
        var prompts = FakePrompts.answering("no");
        open(SshRoute.direct(host(server, AuthMethod.AUTO)), environment, prompts);
        assertEquals(1, prompts.asked.size());
    }

    @Test
    void jumpHostKeepsKeysAndCredentialsApart() throws Exception {
        var jump = server("password-jump");
        var destination = server("password-finale");
        var jumpHost = host(jump, AuthMethod.PASSWORD);
        var finalHost = host(destination, AuthMethod.PASSWORD);
        var prompts = new FakePrompts(prompt -> Optional.of(prompt.fields().isEmpty() ? List.of()
                : List.of(prompt.title().contains(jumpHost.address()) ? "password-jump" : "password-finale")));
        var route = new SshRoute(finalHost, Optional.of(jumpHost));
        var terminal = open(route, environment(), prompts);
        new Output(terminal).await("90x30]");

        assertEquals(4, prompts.asked.size(), prompts.titles().toString());
        assertEquals(List.of("password-jump"), jump.passwords);
        assertEquals(List.of("password-finale"), destination.passwords);
        var known = Files.readAllLines(knownHosts.userFile());
        assertTrue(known.get(0).startsWith(jumpHost.address() + " "));
        assertTrue(known.get(1).startsWith(finalHost.address() + " "));

        // The key of the destination is verified through the jump host too.
        Files.delete(knownHosts.userFile());
        knownHosts.add(finalHost, TestServer.ecKey().getPublic());
        var problem = assertThrows(SshFailure.class, () -> open(route, environment(), prompts));
        assertTrue(problem.getMessage().startsWith("CHIAVE DELL'HOST CAMBIATA"), problem.getMessage());
        assertEquals(List.of("password-finale"), destination.passwords);

        // Both keys can be replaced, each one for its own host.
        knownHosts.replace(jumpHost, knownHosts.keys(jumpHost), TestServer.ecKey().getPublic());
        var review = new FakePrompts(prompt -> {
            boolean forJump = prompt.title().contains(jumpHost.address());
            return Optional.of(List.of(!prompt.title().startsWith("Chiave cambiata")
                    ? forJump ? "password-jump" : "password-finale"
                    : HostKeyChanged.fingerprint(hostKey(forJump ? jump : destination))));
        });
        new Output(open(route, environment(), review)).await("90x30]");
        assertEquals(List.of("Chiave cambiata: " + jumpHost.address(), "Password per " + jumpHost.label(),
                "Chiave cambiata: " + finalHost.address(), "Password per " + finalHost.label()), review.titles());
        assertEquals(List.of(hostKey(jump)), knownHosts.keys(jumpHost));
        assertEquals(List.of(hostKey(destination)), knownHosts.keys(finalHost));
        assertFalse(jump.passwords.contains("password-finale") || destination.passwords.contains("password-jump"));
    }

    private static PublicKey hostKey(TestServer server) {
        try {
            return server.server.getKeyPairProvider().loadKeys(null).iterator().next().getPublic();
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void savedPasswordIsTriedOnceThenTheUserIsAsked() throws Exception {
        var server = server("giusta");
        var prompts = FakePrompts.answering("giusta");
        open(saved(server, "giusta"), prompts);
        assertEquals(1, prompts.asked.size(), "only the host key");
        assertEquals(List.of("giusta"), server.passwords);

        server.passwords.clear();
        open(saved(server, "vecchia"), prompts);
        assertEquals(List.of("vecchia", "giusta"), server.passwords);
        assertEquals("Il server ha rifiutato la password salvata. Potrebbe essere errata.",
                prompts.asked.getLast().message());

        server.passwords.clear();
        var wrong = new FakePrompts(prompt -> Optional.of(prompt.fields().isEmpty() ? List.of() : List.of("errata")));
        var asRoot = new SshHost("127.0.0.1", server.port(), "root", AuthMethod.PASSWORD, Optional.empty(),
                Optional.of(new Secret("vecchia")));
        assertTrue(failure(asRoot, wrong).startsWith("Accesso rifiutato"));
        assertEquals(1, server.passwords.stream().filter("vecchia"::equals).count());
        assertTrue(wrong.asked.getFirst().message().endsWith("non permettere a root di accedere con la password."));
        assertTrue(wrong.asked.get(1).message().startsWith("Password errata, riprova. Il server potrebbe"));
        assertFalse(saved(server, "vecchia").toString().contains("vecchia"));
    }

    @Test
    void savedPasswordAnswersOnlyPlainPasswordPrompts() throws Exception {
        for (var plain : List.of("Password:", "password", "anna@host's password: ", "Password for anna:")) {
            var prompts = FakePrompts.answering("altro");
            assertEquals("segreta", interactiveAnswer(plain, false, prompts), plain);
            assertEquals(1, prompts.asked.size(), plain);
        }
        rejectedSavedPasswordIsExplainedInInteractiveLogins();
        for (var other : List.of("One-time password:", "Password OTP:", "Verification code:", "Codice:",
                "New password:", "Password (token):", "Passphrase:")) {
            var prompts = FakePrompts.answering("codice");
            assertEquals("codice", interactiveAnswer(other, false, prompts), other);
            assertEquals(2, prompts.asked.size(), other);
        }
        assertEquals("codice", interactiveAnswer("Password:", true, FakePrompts.answering("codice")), "visible field");
    }

    private void rejectedSavedPasswordIsExplainedInInteractiveLogins() throws Exception {
        var prompts = FakePrompts.answering("giusta");
        assertEquals("giusta", interactiveAnswer("Password:", false, prompts, "giusta"));
        assertEquals("Il server ha rifiutato la password salvata. Potrebbe essere errata.",
                prompts.asked.getLast().message());
    }

    private String interactiveAnswer(String prompt, boolean echo, FakePrompts prompts) throws Exception {
        return interactiveAnswer(prompt, echo, prompts, null);
    }

    /** Logs in with the saved password "segreta" and returns what the server received. */
    private String interactiveAnswer(String prompt, boolean echo, FakePrompts prompts, String accepted)
            throws Exception {
        var received = new AtomicReference<String>();
        var server = register(new TestServer(TestServer.ecKey(), null));
        server.server.setPasswordAuthenticator(null);
        server.server.setKeyboardInteractiveAuthenticator(new KeyboardInteractiveAuthenticator() {
            @Override
            public InteractiveChallenge generateChallenge(ServerSession session, String user, String language,
                                                          String methods) {
                var challenge = new InteractiveChallenge();
                challenge.setInteractionName("");
                challenge.setInteractionInstruction("");
                challenge.setLanguageTag("");
                challenge.addPrompt(prompt, echo);
                return challenge;
            }

            @Override
            public boolean authenticate(ServerSession session, String user, List<String> responses) {
                received.set(responses.getFirst());
                return accepted == null || accepted.equals(responses.getFirst());
            }
        });
        server.start();
        open(saved(server, "segreta"), prompts);
        return received.get();
    }

    /** Refusing a prompt is a normal choice: no errors in the log, and no other prompt after it. */
    @ParameterizedTest
    @ValueSource(strings = {"password", "interactive", "passphrase", "host key"})
    void refusingAPromptIsNotAnError(String kind) throws Exception {
        var key = keygen("locked", "ed25519", "prova-123");
        var server = register(new TestServer(TestServer.ecKey(), "segreta"));
        // Other methods stay available, so SSHD could try them after the refusal.
        server.server.setKeyboardInteractiveAuthenticator(challenge("123456"));
        server.server.setPublickeyAuthenticator(accept(key));
        if (kind.equals("interactive")) {
            server.requireMethods("keyboard-interactive password");
        }
        server.start();
        var host = switch (kind) {
            case "password" -> saved(server, "vecchia");
            case "passphrase" -> host(server, AuthMethod.AUTO, key);
            default -> host(server, AuthMethod.AUTO);
        };
        var warnings = new CopyOnWriteArrayList<String>();
        var handler = new Handler() {
            @Override
            public void publish(LogRecord entry) {
                if (entry.getLevel().intValue() >= Level.WARNING.intValue()) {
                    warnings.add(entry.getLoggerName() + ": " + entry.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        var logger = Logger.getLogger("org.apache.sshd.client");
        var prompts = new FakePrompts(prompt ->
                prompt.fields().isEmpty() && !kind.equals("host key") ? Optional.of(List.of()) : Optional.empty());
        logger.addHandler(handler);
        try {
            assertEquals("Connessione annullata", failure(host, prompts));
            assertTrue(Fx.waitUntil(() -> server.server.getActiveSessions().isEmpty(), 5_000));
        } finally {
            logger.removeHandler(handler);
        }
        assertEquals(kind.equals("host key") ? 1 : 2, prompts.asked.size(), prompts.titles().toString());
        assertEquals(List.of(), warnings);
    }

    @Test
    void savedPassphraseUnlocksTheKeyOrIsReplacedByTheUser() throws Exception {
        var key = keygen("saved", "ed25519", "prova-123");
        var server = keyServer(key);
        var prompts = FakePrompts.answering("prova-123");
        var host = host(server, AuthMethod.KEY, key);
        open(withSecret(host, "prova-123"), prompts);
        assertEquals(1, prompts.asked.size(), "only the host key");
        open(withSecret(host, "vecchia"), prompts);
        assertEquals(2, prompts.asked.size());
        assertTrue(prompts.asked.getLast().message().startsWith("La passphrase salvata non è corretta."));
        open(withSecret(host, ""), prompts);
        assertFalse(prompts.asked.getLast().message().contains("salvata"));
    }

    private static SshHost saved(TestServer server, String password) {
        return withSecret(host(server, AuthMethod.PASSWORD), password);
    }

    private static SshHost withSecret(SshHost host, String secret) {
        return new SshHost(host.host(), host.port(), host.user(), host.auth(), host.keyFile(),
                Optional.of(new Secret(secret)));
    }

    /** The known type of host key must not limit the type of the user's key. */
    @Test
    void userKeyTypeCanDifferFromTheKnownHostKeyType() throws Exception {
        for (var type : List.of("ed25519", "rsa")) {
            var key = keygen("user-" + type, type, "");
            var server = keyServer(key);
            var prompts = FakePrompts.answering("no");
            open(host(server, AuthMethod.KEY, key), prompts);
            open(host(server, AuthMethod.KEY, key), prompts);
            assertEquals(1, prompts.asked.size(), type);
        }
    }

    @Test
    void asksForTheKnownKeyTypeWhenTheServerHasSeveral() throws Exception {
        var ec = TestServer.ecKey();
        var rsa = TestServer.rsaKey();
        var server = register(new TestServer(ec, "segreta"));
        server.server.setKeyPairProvider(org.apache.sshd.common.keyprovider.KeyPairProvider.wrap(ec, rsa));
        server.start();
        knownHosts.add(host(server, AuthMethod.PASSWORD), rsa.getPublic());
        var prompts = FakePrompts.answering("segreta");
        open(host(server, AuthMethod.PASSWORD), prompts);
        assertEquals(1, prompts.asked.size());
    }

    @Test
    void interruptingRemovesThePromptAndClosesTheConnection() throws Exception {
        var server = server("segreta");
        for (boolean trusted : List.of(false, true)) {
            if (trusted) {
                knownHosts.add(host(server, AuthMethod.PASSWORD),
                        server.server.getKeyPairProvider().loadKeys(null).iterator().next().getPublic());
            }
            var prompts = new FakePrompts(_ -> null);
            var result = new AtomicReference<Exception>();
            var thread = Thread.ofPlatform().start(() -> {
                try {
                    open(host(server, AuthMethod.PASSWORD), prompts);
                } catch (Exception e) {
                    result.set(e);
                }
            });
            assertTrue(Fx.waitUntil(() -> prompts.results.size() == 1, 10_000), "no prompt");
            thread.interrupt();
            assertTrue(thread.join(java.time.Duration.ofSeconds(10)), "still connecting");
            assertEquals("Connessione annullata", result.get().getMessage());
            assertTrue(Fx.waitUntil(() -> prompts.results.getFirst().isCancelled(), 5_000), "prompt left open");
            assertTrue(Fx.waitUntil(() -> server.server.getActiveSessions().isEmpty(), 5_000), "session left open");
        }
    }

    @Test
    void reportsLostConnectionsAndCanReconnect() throws Exception {
        var key = TestServer.ecKey();
        var server = register(new TestServer(key, "segreta")).start();
        int port = server.port();
        var host = host(server, AuthMethod.PASSWORD);
        var terminal = open(host, FakePrompts.answering("segreta"));
        var output = new Output(terminal);
        output.await("90x30]");
        server.close();
        output.awaitEnd();
        assertTrue(terminal.exitCode().isEmpty());
        assertTrue(Fx.waitUntil(() -> !terminal.busy(), 5_000));
        assertTrue(failure(host, FakePrompts.answering("segreta")).endsWith("rifiutata"));

        register(new TestServer(key, "segreta")).startOn(port);
        new Output(open(host, FakePrompts.answering("segreta"))).await("90x30]");
    }

    @Test
    void closingEndsTheRemoteSession() throws Exception {
        var server = server("segreta");
        var terminal = open(host(server, AuthMethod.PASSWORD), FakePrompts.answering("segreta"));
        terminal.close();
        terminal.close();
        assertFalse(terminal.busy());
        assertTrue(Fx.waitUntil(() -> server.server.getActiveSessions().isEmpty(), 5_000));
    }

    @Test
    void worksWithOpenSsh() throws Exception {
        var sshd = Path.of("/usr/sbin/sshd");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isExecutable(sshd), "OpenSSH server not installed");
        var hostKey = keygen("host", "ed25519", "");
        var key = keygen("login", "ed25519", "");
        int port;
        try (var probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        var config = Files.writeString(directory.resolve("sshd_config"), """
                Port %d
                ListenAddress 127.0.0.1
                HostKey %s
                PidFile none
                # The shells are those of the real user, whose history must stay as it is.
                SetEnv HISTFILE=
                AuthorizedKeysFile %s.pub
                StrictModes no
                UsePAM no
                PasswordAuthentication no
                KbdInteractiveAuthentication no
                """.formatted(port, hostKey, key));
        var process = new ProcessBuilder(sshd.toString(), "-D", "-f", config.toString())
                .redirectErrorStream(true).redirectOutput(directory.resolve("sshd.log").toFile()).start();
        resources.add(() -> {
            process.destroy();
            process.waitFor(5, TimeUnit.SECONDS);
        });
        assertTrue(Fx.waitUntil(() -> {
            try (var _ = new java.net.Socket(InetAddress.getLoopbackAddress(), port)) {
                return true;
            } catch (IOException _) {
                return false;
            }
        }, 5_000), "sshd did not start");

        var host = new SshHost("127.0.0.1", port, System.getProperty("user.name"), AuthMethod.KEY, Optional.of(key));
        var terminal = open(host, FakePrompts.answering("no"));
        var output = new Output(terminal);
        send(terminal, "stty size; echo TERM=$TERM; echo FI'NE'\r");
        output.await("FINE");
        assertTrue(output.text().contains("30 90"), output.text());
        assertTrue(output.text().contains("TERM=xterm-256color"), output.text());
        terminal.resize(101, 37, 0, 0);
        send(terminal, "stty size; exit 5\r");
        output.awaitEnd();
        assertTrue(output.text().contains("37 101"), output.text());
        assertEquals(5, terminal.exitCode().orElseThrow());
    }

    // --- Helpers ---

    private TestServer server(String password) throws Exception {
        return register(new TestServer(TestServer.ecKey(), password)).start();
    }

    private TestServer keyServer(Path key) throws Exception {
        var server = register(new TestServer(TestServer.ecKey(), null));
        server.server.setPasswordAuthenticator(null);
        server.server.setPublickeyAuthenticator(accept(key));
        return server.start();
    }

    private <T extends AutoCloseable> T register(T resource) {
        resources.add(resource);
        return resource;
    }

    private SshEnvironment environment() {
        return new SshEnvironment(knownHosts, Optional.empty(), List.of());
    }

    private SshTerminal open(SshHost host, FakePrompts prompts) throws IOException {
        return open(SshRoute.direct(host), environment(), prompts);
    }

    private SshTerminal open(SshRoute route, SshEnvironment environment, FakePrompts prompts) throws IOException {
        return register(SshTerminal.open(ConnectionSpec.separate(route), environment, prompts, 90, 30));
    }

    private String failure(SshHost host, FakePrompts prompts) {
        return assertThrows(SshFailure.class, () -> open(host, prompts)).getMessage();
    }

    private static SshHost host(TestServer server, AuthMethod method) {
        return new SshHost("127.0.0.1", server.port(), "anna", method, Optional.empty());
    }

    private static SshHost host(TestServer server, AuthMethod method, Path key) {
        return new SshHost("127.0.0.1", server.port(), "anna", method, Optional.of(key));
    }

    /** Writes without flushing, like GhosttyFX. */
    private static void send(SshTerminal terminal, String text) throws IOException {
        terminal.input().write(text.getBytes(UTF_8));
    }

    private Path keygen(String name, String type, String passphrase) throws Exception {
        var file = directory.resolve(name);
        var process = new ProcessBuilder("ssh-keygen", "-q", "-t", type, "-N", passphrase, "-f", file.toString())
                .redirectErrorStream(true).start();
        assertTrue(process.waitFor(20, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue());
        return file;
    }

    /** Starts a separate agent. The relative path keeps the socket name within the system limit. */
    private Path startAgent(Path key) throws Exception {
        var socket = Files.createTempDirectory(Path.of("/tmp"), "tessilla").resolve("agent");
        var agent = new ProcessBuilder("ssh-agent", "-D", "-a", socket.toString())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        resources.add(() -> {
            agent.destroy();
            agent.waitFor(5, TimeUnit.SECONDS);
            Files.deleteIfExists(socket);
            Files.delete(socket.getParent());
        });
        assertTrue(Fx.waitUntil(() -> Files.exists(socket), 5_000), "agent did not start");
        var add = new ProcessBuilder("ssh-add", "-q", key.toString());
        add.environment().put("SSH_AUTH_SOCK", socket.toString());
        assertEquals(0, add.start().waitFor());
        return socket;
    }

    private static PublickeyAuthenticator accept(Path key) throws Exception {
        PublicKey expected = AuthorizedKeyEntry.parseAuthorizedKeyEntry(Files.readString(Path.of(key + ".pub")).strip())
                .resolvePublicKey(null, Map.of(), PublicKeyEntryResolver.FAILING);
        return (_, given, _) -> KeyUtils.compareKeys(expected, given);
    }

    private static KeyboardInteractiveAuthenticator challenge(String code) {
        return new KeyboardInteractiveAuthenticator() {
            @Override
            public InteractiveChallenge generateChallenge(ServerSession session, String user, String language,
                                                          String methods) {
                var challenge = new InteractiveChallenge();
                challenge.setInteractionName("Verifica");
                challenge.setInteractionInstruction("Codice \u001b[31mdal‮ telefono");
                challenge.setLanguageTag("");
                challenge.addPrompt("Nome:", true);
                challenge.addPrompt("Codice:", false);
                return challenge;
            }

            @Override
            public boolean authenticate(ServerSession session, String user, List<String> responses) {
                return responses.equals(List.of("anna", code));
            }
        };
    }

    /** Collects the output of a terminal, as a view would do. */
    private static final class Output {

        private final StringBuffer text = new StringBuffer();
        private final Thread reader;

        private Output(SshTerminal terminal) {
            reader = Thread.ofVirtual().start(() -> {
                var buffer = new byte[4_096];
                try {
                    for (int read = terminal.output().read(buffer); read >= 0; read = terminal.output().read(buffer)) {
                        text.append(new String(buffer, 0, read, UTF_8));
                    }
                } catch (IOException _) {
                    // A lost connection may also end with an error.
                }
            });
        }

        private String text() {
            return text.toString();
        }

        private void await(String expected) throws InterruptedException {
            assertTrue(Fx.waitUntil(() -> text().contains(expected), 10_000), "missing " + expected + " in " + text());
        }

        private void awaitEnd() throws InterruptedException {
            assertTrue(reader.join(java.time.Duration.ofSeconds(10)), "output did not end");
        }
    }
}
