package app.tessera.ui;

import app.tessera.layout.PaneId;
import app.tessera.layout.Side;
import app.tessera.ssh.AuthMethod;
import app.tessera.ssh.KnownHosts;
import app.tessera.ssh.SshEnvironment;
import app.tessera.ssh.SshHost;
import app.tessera.ssh.SshRoute;
import app.tessera.ssh.SshTerminal;
import app.tessera.terminal.Appearance;
import app.tessera.terminal.TerminalSession;
import app.tessera.terminal.UserPrompts.Field;
import app.tessera.terminal.UserPrompts.Prompt;
import app.tessera.testing.Fx;
import app.tessera.testing.IsolatedInput;
import app.tessera.testing.TestServer;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Drives the real interface against a temporary SSH server. */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class SshPaneTest {

    @TempDir
    Path directory;

    private WorkspaceView view;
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
            }, Appearance.defaults(), _ -> true, () -> { }, () -> { });
            stage = new Stage();
            input = new IsolatedInput(stage);
            stage.setTitle("Tessera UI test");
            stage.setScene(new Scene(view, 1000, 640));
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
        run(() -> view.openTab(SshTerminal.factory(SshRoute.direct(host), environment, "server di prova")));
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
        Fx.save(Fx.snapshot(view), "ssh-3-lost");
        press(pane, "Riconnetti");
        assertTrue(Fx.waitUntil(() -> endedText(pane).contains("rifiutata"), 10_000), endedText(pane));
        server = new TestServer(key, "giusta").startOn(port);
        press(pane, "Riconnetti");
        awaitPrompt(pane, "Password per anna@");
        assertFalse(has(pane, ".session-ended"));
        type("giusta");
        awaitText(pane, "xterm-256color");
        assertEquals(1, server.server.getActiveSessions().size());
    }

    @Test
    void closingThePaneWhileConnectingClosesTheConnection() throws Exception {
        server = new TestServer(TestServer.ecKey(), "giusta").start();
        var host = new SshHost("127.0.0.1", server.port(), "anna", AuthMethod.AUTO, Optional.empty());
        var environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
        run(() -> view.openTab(SshTerminal.factory(SshRoute.direct(host), environment, "prova")));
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

    /** For example, while the user looks for a code in the browser. */
    @Test
    void promptIsReadyToTypeWhenItAppearsWhileAnotherWindowIsActive() throws Exception {
        var start = new CompletableFuture<Void>();
        var answer = new AtomicReference<CompletableFuture<Optional<List<String>>>>();
        run(() -> view.openTab(waitingFactory(start, answer)));
        var pane = focused();
        // Window managers may refuse to activate another window, but a minimized one is never active.
        run(() -> stage.setIconified(true));
        assertTrue(Fx.waitUntil(() -> get(() -> !stage.isFocused()), 5_000), "the window is still active");
        start.complete(null);
        awaitPrompt(pane, "Segreto");
        assertTrue(get(() -> stage.getScene().getFocusOwner() instanceof PasswordField));
        answer.get().complete(Optional.empty());
        assertTrue(Fx.waitUntil(() -> !has(pane, ".prompt-form"), 5_000));
        assertTrue(get(() -> Focus.isInside(view.frame(pane))));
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

    private void press(PaneId pane, String text) throws Exception {
        run(() -> view.frame(pane).lookupAll(".button").stream().map(Button.class::cast)
                .filter(button -> button.getText().equals(text)).findFirst()
                .orElseThrow(() -> new AssertionError("No button " + text)).fire());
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
