package app.tessera.ui;

import app.tessera.ssh.AuthMethod;
import app.tessera.ssh.ConnectionSpec;
import app.tessera.ssh.KnownHosts;
import app.tessera.ssh.SshEnvironment;
import app.tessera.ssh.SshHost;
import app.tessera.ssh.SshRoute;
import app.tessera.ssh.SshTerminal;
import app.tessera.terminal.Appearance;
import app.tessera.terminal.TerminalSession;
import app.tessera.testing.Fx;
import app.tessera.testing.IsolatedInput;
import app.tessera.testing.SilentHost;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Connects real panes to a host that never answers. */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class SilentHostTest {

    @TempDir
    Path directory;

    private WorkspaceView view;
    private Stage stage;
    private SshEnvironment environment;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @AfterEach
    void close() throws Exception {
        run(() -> {
            view.close();
            stage.close();
        });
    }

    /** Each tab used to wait for its turn: three tabs took three times as long. */
    @Test
    void everyTabOfTheSameHostFailsTogether() throws Exception {
        try (var host = new SilentHost()) {
            show(ssh(host));
            long start = System.nanoTime();
            for (int i = 0; i < 3; i++) {
                run(view::newTab);
            }
            await("no waiting time", 8_000, () -> opening().contains("In attesa da"));
            assertTrue(get(() -> opening().contains("host spento")));
            Fx.save(Fx.snapshot(view), "silent-1-waiting");
            await("some tab is still waiting", 20_000, () -> endings().size() == 3);
            long seconds = (System.nanoTime() - start) / 1_000_000_000;
            assertTrue(seconds < 15, "seconds: " + seconds);
            assertTrue(get(this::endings).stream().allMatch(text -> text.contains("non risponde")
                    && text.contains("acceso")), () -> "" + get(this::endings));
            assertEquals("", get(this::opening));
            Fx.save(Fx.snapshot(view), "silent-2-failed");
        }
    }

    @Test
    void cancellingTakesEffectAtOnceAndAllowsAnotherAttempt() throws Exception {
        try (var host = new SilentHost()) {
            show(ssh(host));
            run(view::newTab);
            await("not connecting", 5_000, () -> !opening().isEmpty());
            run(() -> cancelButton().requestFocus());
            run(() -> cancelButton().fire());
            var cancelled = List.of("Connessione annullata. Premi Spazio per riconnetterti.");
            assertEquals(cancelled, get(this::endings));
            assertEquals("", get(this::opening));
            assertTrue(get(() -> Focus.isInside(view)), "the keyboard must stay in the pane");
            Thread.sleep(500);
            assertEquals(cancelled, get(this::endings), "the end must not change later");

            run(() -> button("Riconnetti").fire());
            await("not connecting again", 5_000, () -> !opening().isEmpty() && endings().isEmpty());
        }
        // The pool must not remember anything: it could contain a password.
        run(view::close);
    }

    /** Some operations of the system, like looking up a name, cannot be interrupted. */
    @Test
    void cancellingWorksEvenIfTheWorkCannotBeInterrupted() throws Exception {
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var interrupted = new AtomicBoolean();
        show(new TerminalSession.Factory() {
            @Override
            public TerminalSession open(int columns, int rows, app.tessera.terminal.UserPrompts prompts) {
                calls.incrementAndGet();
                while (true) {
                    try {
                        release.await();
                        throw new IllegalStateException("too late");
                    } catch (InterruptedException _) {
                        interrupted.set(true);
                    }
                }
            }

            @Override
            public String title() {
                return "bloccato";
            }
        });
        try {
            run(view::newTab);
            await("not connecting", 5_000, () -> !opening().isEmpty() && calls.get() == 1);
            run(() -> cancelButton().fire());
            assertEquals(List.of("Connessione annullata"), get(this::endings));
            assertTrue(Fx.waitUntil(interrupted::get, 2_000));
        } finally {
            release.countDown();
        }
        Thread.sleep(500);
        assertEquals(List.of("Connessione annullata"), get(this::endings), "a late error must not appear");
        assertFalse(get(() -> view.workspace().tabs().isEmpty()));
    }

    // --- Helpers ---

    private TerminalSession.Factory ssh(SilentHost silent) {
        environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
        var host = new SshHost("127.0.0.1", silent.port(), "anna", AuthMethod.PASSWORD, Optional.empty());
        return SshTerminal.factory(_ -> ConnectionSpec.shared(SshRoute.direct(host)), environment, "host spento", "");
    }

    private void show(TerminalSession.Factory factory) throws Exception {
        run(() -> {
            view = new WorkspaceView(factory, Appearance.defaults(), _ -> true, () -> { });
            stage = new Stage();
            new IsolatedInput(stage);
            stage.setTitle("Tessera UI test");
            stage.setScene(new Themes().install(new Scene(view, 900, 500)));
            stage.show();
        });
    }

    /** Texts shown by the tabs whose session has ended. */
    private List<String> endings() {
        var texts = new ArrayList<String>();
        view.workspace().panes().forEach(pane -> {
            var bar = view.frame(pane).terminal().lookup(".session-ended");
            if (bar != null) {
                texts.add(((Label) bar.lookup(".label")).getText());
            }
        });
        return texts;
    }

    private TerminalPane terminal() {
        return view.frame(view.workspace().selectedTab().orElseThrow().focused()).terminal();
    }

    /** Text shown while connecting, or an empty string. */
    private String opening() {
        var box = terminal().lookup(".session-opening");
        return box == null ? "" : ((Label) box.lookup(".label")).getText();
    }

    private Button cancelButton() {
        return (Button) terminal().lookup("#session-cancel");
    }

    /** By the text of the button, or by what it says for the icons that have no text. */
    private Button button(String text) {
        return terminal().lookupAll(".session-ended .button").stream().map(Button.class::cast)
                .filter(button -> text.equals(button.getText()) || text.equals(button.getAccessibleText()))
                .findFirst().orElseThrow();
    }

    private static void await(String problem, long millis, Callable<Boolean> condition) throws Exception {
        assertTrue(Fx.waitUntil(() -> get(condition), millis), problem);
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
