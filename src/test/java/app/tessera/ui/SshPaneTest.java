package app.tessera.ui;

import app.tessera.layout.PaneId;
import app.tessera.layout.Side;
import app.tessera.profile.HostProfile;
import app.tessera.profile.ProfileStore;
import app.tessera.profile.RouteResolver;
import app.tessera.settings.Theme;
import app.tessera.ssh.AuthMethod;
import app.tessera.ssh.ConnectionSpec;
import app.tessera.ssh.KnownHosts;
import app.tessera.ssh.SshEnvironment;
import app.tessera.ssh.SshHost;
import app.tessera.ssh.SshRoute;
import app.tessera.ssh.SshTerminal;
import app.tessera.terminal.Appearance;
import app.tessera.terminal.TerminalSession;
import app.tessera.terminal.UserPrompts.Field;
import app.tessera.terminal.UserPrompts.Prompt;
import app.tessera.testing.FreezableProxy;
import app.tessera.testing.Fx;
import app.tessera.testing.IsolatedInput;
import app.tessera.testing.Menus;
import app.tessera.testing.TestServer;
import app.tessera.vault.Credential.PasswordCredential;
import app.tessera.vault.Secret;
import app.tessera.vault.TestVaults;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.digest.BuiltinDigests;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Drives the real interface against a temporary SSH server. */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class SshPaneTest {

    @TempDir
    Path directory;

    private WorkspaceView view;
    private final Themes themes = new Themes();
    private Stage stage;
    private IsolatedInput input;
    private TestServer server;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        run(() -> {
            view = new WorkspaceView((_, _, _) -> {
                throw new IOException("not used");
            }, Appearance.defaults(), _ -> true, () -> { });
            stage = new Stage();
            input = new IsolatedInput(stage);
            stage.setTitle("Tessera UI test");
            stage.setScene(themes.install(new Scene(view, 1000, 640)));
            stage.show();
        });
    }

    @AfterEach
    void close() throws Exception {
        run(() -> {
            view.close();
            stage.close();
        });
        if (server != null) {
            assertTrue(Fx.waitUntil(() -> server.server.getActiveSessions().isEmpty(), 5_000), "connection leaked");
            server.close();
        }
    }

    @Test
    void connectsMovesDropsAndReconnects() throws Exception {
        var key = TestServer.ecKey();
        server = new TestServer(key, "giusta").start();
        int port = server.port();
        var host = new SshHost("127.0.0.1", port, "anna", AuthMethod.PASSWORD, Optional.empty());
        var environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
        run(() -> view.openTab(SshTerminal.factory(_ -> ConnectionSpec.separate(SshRoute.direct(host)), environment, "server di prova", "")));
        var pane = focused();

        awaitPrompt(pane, "Host sconosciuto");
        Fx.save(Fx.snapshot(view), "ssh-1-host");
        assertTrue(get(() -> stage.getScene().getFocusOwner() instanceof Button button
                && button.getText().equals("Annulla")), "a confirmation must start on the safe choice");
        assertTrue(server.passwords.isEmpty());
        press(pane, "Considera affidabile");
        awaitPrompt(pane, "Password per anna@");
        Fx.save(Fx.snapshot(view), "ssh-2-password");
        assertTrue(get(() -> stage.getScene().getFocusOwner() instanceof PasswordField));
        assertEquals("server di prova", get(() -> view.frame(pane).title()));
        type("sbagliata");
        awaitPrompt(pane, "Password errata");
        type("giusta");
        awaitText(pane, "xterm-256color");
        assertTrue(get(() -> Focus.isInside(view.frame(pane).terminal().view())), "the terminal must get the focus back");
        send(pane, "ciao\r");
        awaitText(pane, "echo:ciao");
        assertTrue(get(() -> view.frame(pane).terminal().busy()));

        // A split opens a second connection. Moving a pane opens none.
        run(() -> view.split(pane, Side.RIGHT));
        var second = focused();
        awaitPrompt(second, "Password per anna@");
        type("giusta");
        awaitText(second, "xterm-256color");
        assertEquals(2, server.server.getActiveSessions().size());
        run(() -> view.apply(view.workspace().movePaneToNewTab(pane,
                new app.tessera.workspace.TabId(1_000), 1)));
        send(pane, "spostato\r");
        awaitText(pane, "echo:spostato");
        assertEquals(1, get(() -> TerminalText.count(view.frame(pane).terminal().view(), "echo:ciao")));
        assertEquals(2, server.server.getActiveSessions().size());
        run(() -> view.closePane(second));
        assertTrue(Fx.waitUntil(() -> server.server.getActiveSessions().size() == 1, 5_000));

        server.close();
        assertTrue(Fx.waitUntil(() -> has(pane, ".session-ended"), 10_000), "the lost connection was not noticed");
        awaitText(pane, "SSH  server di prova: sessione chiusa\nPremi Spazio per riconnetterti");
        Fx.save(Fx.snapshot(view), "ssh-3-lost");
        pressSpace();
        assertTrue(Fx.waitUntil(() -> endedText(pane).contains("rifiutata"), 10_000), endedText(pane));
        assertTrue(endedText(pane).endsWith(". Premi Spazio per riconnetterti."), endedText(pane));
        Fx.save(Fx.snapshot(view), "ssh-4-refused");
        server = new TestServer(key, "giusta").startOn(port);
        pressSpace();
        awaitPrompt(pane, "Password per anna@");
        assertFalse(has(pane, ".session-ended"));
        type("giusta");
        awaitText(pane, "xterm-256color");
        assertEquals(1, server.server.getActiveSessions().size());
    }

    @Test
    void disconnectsAndReconnectsFromTheMenu() throws Exception {
        server = new TestServer(TestServer.ecKey(), "giusta").start();
        var pane = connect(server.port());
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> {
                themes.set(theme);
                // Outside of tests, the next frame does this. A menu takes its colors from here.
                view.applyCss();
            });
            Menus.assertReadable(() -> Menus.request(input, view.frame(pane).terminal().view()), theme,
                    "menu-terminal-ssh");
        }
        assertTrue(get(() -> view.frame(pane).terminal().hasFiles()));
        choose(pane, "Disconnetti");
        assertEquals("Disconnesso", endedText(pane));
        assertFalse(get(() -> view.frame(pane).terminal().hasFiles()));
        assertFalse(get(() -> view.frame(pane).terminal().hasForwards()));
        awaitText(pane, "SSH  prova: sessione chiusa\nPremi Spazio per riconnetterti");
        assertTrue(get(() -> TerminalText.count(view.frame(pane).terminal().view(), "xterm-256color")) > 0,
                "the text must stay");
        assertTrue(Fx.waitUntil(() -> server.server.getActiveSessions().isEmpty(), 5_000), "still connected");
        Thread.sleep(300);
        assertEquals("Disconnesso", endedText(pane));
        assertFalse(has(pane, ".session-ended.problem"));
        assertTrue(get(() -> menuItem(pane, "Disconnetti").isDisable()));
        Fx.save(Fx.snapshot(view), "ssh-7-disconnected");

        pressSpace();
        awaitPrompt(pane, "Password per anna@");
        assertFalse(has(pane, ".session-ended"));
        choose(pane, "Disconnetti");
        assertTrue(endedText(pane).startsWith("Connessione annullata."), endedText(pane));
        assertTrue(Fx.waitUntil(() -> !has(pane, ".prompt-form"), 5_000), "the prompt is still there");

        choose(pane, "Riconnetti");
        awaitPrompt(pane, "Password per anna@");
        type("giusta");
        awaitText(pane, "xterm-256color");
        send(pane, "prima\r");
        awaitText(pane, "echo:prima");

        // While connected, it replaces the session.
        choose(pane, "Riconnetti");
        awaitPrompt(pane, "Password per anna@");
        type("giusta");
        awaitText(pane, "xterm-256color");
        assertEquals(0, get(() -> TerminalText.count(view.frame(pane).terminal().view(), "echo:prima")));
        assertTrue(Fx.waitUntil(() -> server.server.getActiveSessions().size() == 1, 5_000), "connection leaked");
        assertEquals("", endedText(pane));
    }

    /** As when the network is lost: the server never answers that the shell is closed. */
    @Test
    void disconnectsFromAServerThatNoLongerAnswers() throws Exception {
        server = new TestServer(TestServer.ecKey(), "giusta").start();
        try (var proxy = new FreezableProxy(server.port())) {
            var pane = connect(proxy.port());
            proxy.freeze();
            long start = System.nanoTime();
            choose(pane, "Disconnetti");
            assertEquals("Disconnesso", endedText(pane));
            awaitText(pane, "SSH  prova: sessione chiusa");
            long millis = (System.nanoTime() - start) / 1_000_000;
            System.out.println("disconnected from a frozen server in " + millis + " ms");
            assertTrue(millis < 2_000, "milliseconds: " + millis);
            assertEquals("Disconnesso", endedText(pane));
        }
    }

    private PaneId connect(int port) throws Exception {
        var host = new SshHost("127.0.0.1", port, "anna", AuthMethod.PASSWORD, Optional.empty());
        var environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
        run(() -> view.openTab(SshTerminal.factory(
                _ -> ConnectionSpec.separate(SshRoute.direct(host)), environment, "prova", "")));
        var pane = focused();
        awaitPrompt(pane, "Host sconosciuto");
        press(pane, "Considera affidabile");
        awaitPrompt(pane, "Password per anna@");
        type("giusta");
        awaitText(pane, "xterm-256color");
        return pane;
    }

    private MenuItem menuItem(PaneId pane, String text) {
        return view.terminalMenu(pane).getItems().stream().filter(item -> text.equals(item.getText()))
                .findFirst().orElseThrow(() -> new AssertionError("No menu item " + text));
    }

    private void choose(PaneId pane, String text) throws Exception {
        run(() -> {
            var item = menuItem(pane, text);
            assertFalse(item.isDisable(), text);
            item.fire();
        });
    }

    /** The whole path: save, restart, unlock and connect. No secret may appear in files or logs. */
    @Test
    void connectsWithTheVaultAfterARestartWithoutLeakingSecrets() throws Exception {
        var master = "PRINCIPALE-di-prova";
        var login = "SEGRETO-di-prova";
        server = new TestServer(TestServer.ecKey(), login).start();
        var vaultFile = directory.resolve("vault.json");
        var profiles = directory.resolve("profiles.json");
        var log = new StringBuffer();
        var handler = new Handler() {
            @Override
            public void publish(LogRecord entry) {
                log.append(new SimpleFormatter().format(entry)).append('\n');
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        handler.setLevel(Level.ALL);
        var loggers = List.of(Logger.getLogger("app.tessera"), Logger.getLogger("org.apache.sshd"));
        loggers.forEach(logger -> {
            logger.setLevel(Level.FINE);
            logger.setUseParentHandlers(false);
            logger.addHandler(handler);
        });
        try {
            var first = TestVaults.at(vaultFile);
            first.create(master);
            var credential = new PasswordCredential(UUID.randomUUID(), "login", "anna", new Secret(login));
            first.save(credential);
            ProfileStore.open(profiles).save(new HostProfile(UUID.randomUUID(), "con vault", "", "127.0.0.1",
                    server.port(), "", AuthMethod.AUTO, "", null, credential.id()));

            // New objects read everything from disk, as after a restart.
            var vault = TestVaults.at(vaultFile);
            var profile = ProfileStore.open(profiles).hosts().getFirst();
            var resolver = new RouteResolver(vault);
            var environment = new SshEnvironment(
                    new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
            var factory = SshTerminal.factory(
                    prompts ->
                    ConnectionSpec.separate(resolver.resolve(profile, Optional.empty(), prompts)), environment, profile.name(), "");
            run(() -> view.openTab(factory));
            var pane = focused();
            awaitPrompt(pane, "Sblocca il vault");
            type("sbagliata!!");
            awaitPrompt(pane, "Password errata");
            Fx.save(Fx.snapshot(view), "ssh-4-vault");
            type(master);
            awaitPrompt(pane, "Host sconosciuto");
            press(pane, "Considera affidabile");
            awaitText(pane, "xterm-256color");
            assertEquals(List.of(login), server.passwords);

            // Locking the vault leaves the open session alone.
            vault.lock();
            send(pane, "ancora qui\r");
            awaitText(pane, "echo:ancora qui");
            run(() -> view.closePane(pane));
        } finally {
            loggers.forEach(logger -> {
                logger.removeHandler(handler);
                logger.setUseParentHandlers(true);
                logger.setLevel(null);
            });
        }
        assertTrue(log.length() > 1_000, "the debug log was not captured");
        for (var secret : List.of(master, login, "sbagliata!!")) {
            assertFalse(log.toString().contains(secret), "secret in the log");
            for (var encoded : List.of(secret, Base64.getEncoder().withoutPadding().encodeToString(secret.getBytes()))) {
                try (var files = Files.walk(directory)) {
                    for (var file : files.filter(Files::isRegularFile).toList()) {
                        assertFalse(Files.readString(file).contains(encoded), "secret in " + file.getFileName());
                    }
                }
            }
        }
    }

    @Test
    void changedKeyIsReplacedOnlyWithTheFingerprintCheckedByTheUser() throws Exception {
        var key = TestServer.ecKey();
        server = new TestServer(key, "giusta").start();
        var host = new SshHost("127.0.0.1", server.port(), "anna", AuthMethod.PASSWORD, Optional.empty());
        var knownHosts = new KnownHosts(directory.resolve("known_hosts"), List.of());
        knownHosts.add(host, TestServer.ecKey().getPublic());
        var environment = new SshEnvironment(knownHosts, Optional.empty(), List.of());
        run(() -> view.openTab(SshTerminal.factory(
                _ -> ConnectionSpec.separate(SshRoute.direct(host)), environment, "prova", "")));
        var pane = focused();
        var fingerprint = KeyUtils.getFingerPrint(BuiltinDigests.sha256, key.getPublic());

        awaitPrompt(pane, "Chiave cambiata");
        awaitPrompt(pane, fingerprint);
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> themes.set(theme));
            Thread.sleep(300);
            Fx.save(Fx.snapshot(view), "ssh-5-changed-" + theme);
        }
        var fields = get(() -> view.frame(pane).lookupAll(".prompt-form .text-field").stream()
                .map(TextField.class::cast).toList());
        assertEquals(2, fields.size());
        assertTrue(get(() -> !fields.getFirst().isEditable()
                && fields.getFirst().getText().endsWith("/etc/ssh/ssh_host_ecdsa_key.pub")));
        assertTrue(get(() -> fields.stream().noneMatch(field -> field.getText().contains(fingerprint))),
                "the fingerprint must not be in a field, where it could be copied");
        assertSame(fields.getLast(), get(() -> stage.getScene().getFocusOwner()));

        // Enter in the empty field must not be enough.
        type("");
        awaitPrompt(pane, "Incolla l'impronta");
        // Not the button under the prompt, which cancels the whole connection.
        run(() -> view.frame(pane).lookupAll(".prompt-buttons .button").stream().map(Button.class::cast)
                .filter(button -> button.getText().equals("Annulla")).findFirst().orElseThrow().fire());
        assertTrue(Fx.waitUntil(() -> endedText(pane).contains("CHIAVE DELL'HOST CAMBIATA"), 5_000), endedText(pane));
        assertTrue(has(pane, ".session-ended.problem"));

        // Even in a small pane the buttons can be reached.
        run(() -> {
            stage.setWidth(420);
            stage.setHeight(320);
        });
        press(pane, "Riconnetti");
        awaitPrompt(pane, "Chiave cambiata");
        type("SHA256:" + "A".repeat(43));
        awaitPrompt(pane, "NON COINCIDE");
        Thread.sleep(300);
        assertTrue(get(() -> {
            var scroll = (ScrollPane) view.frame(pane).lookup(".prompt-form .scroll-pane");
            scroll.setVvalue(scroll.getVmax());
            scroll.layout();
            var accept = view.frame(pane).lookupAll(".prompt-buttons .button").stream().map(Button.class::cast)
                    .filter(button -> button.getText().startsWith("Sostituisci")).findFirst().orElseThrow();
            return scroll.localToScene(scroll.getBoundsInLocal())
                    .contains(accept.localToScene(accept.getLayoutBounds()));
        }), "the button is not visible");
        Fx.save(Fx.snapshot(view), "ssh-6-changed-small");
        type("256 " + fingerprint + " root@server (ECDSA)");
        awaitPrompt(pane, "Password per anna@");
        assertTrue(server.passwords.isEmpty());
        type("giusta");
        awaitText(pane, "xterm-256color");
        assertEquals(List.of(key.getPublic()), knownHosts.keys(host));
    }

    @Test
    void refusingAPromptEndsTheConnectionWithoutAnError() throws Exception {
        server = new TestServer(TestServer.ecKey(), "giusta").start();
        var host = new SshHost("127.0.0.1", server.port(), "anna", AuthMethod.AUTO, Optional.empty());
        var environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
        run(() -> view.openTab(SshTerminal.factory(_ -> ConnectionSpec.separate(SshRoute.direct(host)), environment, "prova", "")));
        var pane = focused();
        awaitPrompt(pane, "Host sconosciuto");
        press(pane, "Considera affidabile");
        awaitPrompt(pane, "Password per anna@");
        press(pane, "Annulla");
        assertTrue(Fx.waitUntil(() -> endedText(pane).startsWith("Connessione annullata."), 5_000), endedText(pane));
        assertFalse(has(pane, ".session-ended.problem"));
        assertFalse(has(pane, ".prompt-form"));
        assertTrue(server.passwords.isEmpty());
    }

    @Test
    void closingThePaneWhileConnectingClosesTheConnection() throws Exception {
        server = new TestServer(TestServer.ecKey(), "giusta").start();
        var host = new SshHost("127.0.0.1", server.port(), "anna", AuthMethod.AUTO, Optional.empty());
        var environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
        run(() -> view.openTab(SshTerminal.factory(_ -> ConnectionSpec.separate(SshRoute.direct(host)), environment, "prova", "")));
        var pane = focused();
        awaitPrompt(pane, "Host sconosciuto");
        assertEquals(1, server.server.getActiveSessions().size());
        run(() -> view.closePane(pane));
        assertTrue(Fx.waitUntil(() -> server.server.getActiveSessions().isEmpty(), 5_000));
        assertTrue(server.passwords.isEmpty());
    }

    @Test
    void backgroundPromptsNeverTakeTheKeyboard() throws Exception {
        var start = new CompletableFuture<Void>();
        var answer = new AtomicReference<CompletableFuture<Optional<List<String>>>>();
        var waiting = waitingFactory(start, answer);
        run(() -> view.openTab(waiting));
        var background = focused();
        run(() -> view.openTab(waitingFactory(new CompletableFuture<>(), new AtomicReference<>())));
        var active = focused();
        run(() -> view.apply(view.workspace().movePane(active, background, Side.RIGHT)));
        start.complete(null);

        awaitPrompt(background, "Segreto");
        assertTrue(get(() -> Focus.isInside(view.frame(active))));
        assertFalse(get(() -> Focus.isInside(view.frame(background))));

        // Choosing the pane moves the keyboard into its prompt. Escape refuses and gives the focus back.
        run(() -> view.apply(view.workspace().focus(background)));
        var field = (TextField) get(() -> stage.getScene().getFocusOwner());
        assertTrue(field instanceof PasswordField);
        run(() -> {
            field.setText("da dimenticare");
            input.send(field, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE, false, false, false, false));
        });
        assertEquals(Optional.empty(), answer.get().join());
        assertTrue(Fx.waitUntil(() -> !has(background, ".prompt-form"), 5_000));
        assertEquals("", get(field::getText));
        assertTrue(get(() -> Focus.isInside(view.frame(background))));
    }

    /**
     * For example, while the user looks for a code in the browser. A window that was never shown is
     * never active, whatever the window manager does.
     */
    @Test
    void promptIsReadyToTypeWhenItAppearsWhileAnotherWindowIsActive() throws Exception {
        var start = new CompletableFuture<Void>();
        var answer = new AtomicReference<CompletableFuture<Optional<List<String>>>>();
        var pane = get(() -> new TerminalPane(waitingFactory(start, answer), Appearance.defaults(), () -> { }));
        var scene = get(() -> {
            var created = new Themes().install(new Scene(pane, 800, 500));
            new Stage().setScene(created);
            pane.requestFocus();
            return created;
        });
        try {
            assertFalse(get(() -> scene.getWindow().isFocused()), "precondition: the window is not active");
            assertTrue(get(() -> Focus.isInside(pane)), "precondition: the pane is in use");
            start.complete(null);
            assertTrue(Fx.waitUntil(() -> get(() -> pane.lookup(".prompt-form") != null), 10_000), "no prompt");
            assertTrue(get(() -> scene.getFocusOwner() instanceof PasswordField), "the prompt is not ready to type");
            answer.get().complete(Optional.empty());
            assertTrue(Fx.waitUntil(() -> get(() -> pane.lookup(".prompt-form") == null), 5_000));
            assertTrue(get(() -> Focus.isInside(pane)), "the focus was lost");
        } finally {
            run(pane::close);
        }
    }

    @Test
    void cancelledPromptsDisappearAndClosingCancelsThem() throws Exception {
        var start = new CompletableFuture<Void>();
        start.complete(null);
        var answer = new AtomicReference<CompletableFuture<Optional<List<String>>>>();
        run(() -> view.openTab(waitingFactory(start, answer)));
        var first = focused();
        awaitPrompt(first, "Segreto");
        answer.get().cancel(false);
        assertTrue(Fx.waitUntil(() -> !has(first, ".prompt-form"), 5_000));

        run(() -> view.openTab(waitingFactory(start, answer)));
        var second = focused();
        awaitPrompt(second, "Segreto");
        run(() -> view.closePane(second));
        assertTrue(answer.get().isCancelled());
    }

    private static TerminalSession.Factory waitingFactory(
            CompletableFuture<Void> start, AtomicReference<CompletableFuture<Optional<List<String>>>> answer) {
        return (_, _, prompts) -> {
            start.get();
            answer.set(prompts.ask(new Prompt("Segreto", "", List.of(new Field("Password", true)), "OK")));
            answer.get().get();
            throw new IOException("finito");
        };
    }

    private PaneId focused() {
        return get(() -> view.workspace().selectedTab().orElseThrow().focused());
    }

    private void awaitPrompt(PaneId pane, String text) throws Exception {
        assertTrue(Fx.waitUntil(() -> get(() -> view.frame(pane).lookupAll(".prompt-form .label").stream()
                .anyMatch(node -> ((Label) node).getText().contains(text))), 10_000), "missing prompt: " + text);
    }

    private void awaitText(PaneId pane, String text) throws Exception {
        assertTrue(Fx.waitUntil(() ->
                get(() -> TerminalText.count(view.frame(pane).terminal().view(), text)) > 0, 10_000), "missing " + text);
    }

    /** Types in the focused field and confirms. */
    private void type(String text) throws Exception {
        run(() -> {
            var field = (TextField) stage.getScene().getFocusOwner();
            field.setText(text);
            field.fireEvent(new javafx.event.ActionEvent());
        });
    }

    private void send(PaneId pane, String text) throws Exception {
        assertTrue(Fx.waitUntil(() -> get(() -> view.frame(pane).terminal().view().sendText(text)), 5_000));
    }

    /** In the terminal, which must have the focus. */
    private void pressSpace() throws Exception {
        run(() -> {
            var terminal = view.frame(view.workspace().selectedTab().orElseThrow().focused()).terminal();
            assertTrue(Focus.isInside(terminal.view()), "the terminal must have the focus");
            for (var type : List.of(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
                input.send(stage.getScene().getFocusOwner(),
                        new KeyEvent(type, "", "", KeyCode.SPACE, false, false, false, false));
            }
        });
    }

    /** By the text of the button, or by what it says for the icons that have no text. */
    private void press(PaneId pane, String text) throws Exception {
        run(() -> view.frame(pane).lookupAll(".button").stream().map(Button.class::cast)
                .filter(button -> text.equals(button.getText()) || text.equals(button.getAccessibleText()))
                .findFirst().orElseThrow(() -> new AssertionError("No button " + text)).fire());
    }

    private boolean has(PaneId pane, String selector) {
        return get(() -> view.frame(pane).lookup(selector) != null);
    }

    private String endedText(PaneId pane) {
        return get(() -> view.frame(pane).lookup(".session-ended .label") instanceof Label label
                ? label.getText() : "");
    }

    private static void run(Runnable action) throws Exception {
        Fx.call(() -> {
            action.run();
            return null;
        });
    }

    private static <T> T get(Callable<T> action) {
        try {
            return Fx.call(action);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
