package app.tessilla.ui;

import java.util.Optional;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.Clipboard;
import app.tessilla.terminal.Appearance;
import app.tessilla.terminal.LocalTerminal;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.terminal.UserPrompts;
import app.tessilla.testing.Fx;
import app.tessilla.testing.IsolatedInput;
import io.github.vlaaad.ghosttyfx.TerminalState;
import javafx.event.Event;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.input.InputMethodEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(40)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class TerminalPaneTest {

    private final AtomicReference<LocalTerminal> terminal = new AtomicReference<>();
    private TerminalPane pane;
    private final Themes themes = new Themes();
    private Stage stage;
    private IsolatedInput input;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @AfterEach
    void closeWindow() throws Exception {
        Fx.call(() -> {
            pane.close();
            stage.close();
            return null;
        });
    }

    @Test
    void reportsExitCodeAndRestarts() throws Exception {
        var opened = new AtomicInteger();
        show((columns, rows, _) -> {
            opened.incrementAndGet();
            return run(columns, rows, "/bin/sh", "-c", "echo bye; exit 3");
        });
        assertTrue(waitForMessage("codice 3"), "message: " + message());
        Fx.save(Fx.snapshot(pane), "pane-exit");

        Fx.call(() -> {
            pane.restart();
            return null;
        });
        assertTrue(Fx.waitUntil(() -> opened.get() == 2, 15_000), "not restarted");
        assertTrue(waitForMessage("codice 3"), "second run did not report its end");
    }

    @Test
    void onlySpaceReconnectsAndIsNotSentToTheNewSession() throws Exception {
        var captured = Files.createTempFile("tessilla-input", ".bin");
        try {
            var opened = new AtomicInteger();
            show(connection((columns, rows) -> opened.incrementAndGet() == 1
                    ? run(columns, rows, "/bin/sh", "-c", "echo riga normale")
                    : run(columns, rows, "/bin/sh", "-c", "stty raw -echo; printf pronto; exec cat > \"$0\"",
                            captured.toString())));
            assertTrue(waitForMessage("codice 0"), "message: " + message());
            // Before reading the text, which selects it.
            Fx.save(Fx.snapshot(pane), "pane-disconnected");
            // Right after the output: the cursor has not moved.
            awaitText("riga normale\n\n SSH  web: sessione chiusa\nPremi Spazio per riconnetterti");
            assertTrue(Fx.call(() -> Focus.isInside(pane.view())), "the terminal must keep the focus");

            Fx.call(() -> {
                // A space pressed before the end of the session.
                key(KeyEvent.KEY_RELEASED, KeyCode.SPACE, false);
                for (var code : List.of(KeyCode.ENTER, KeyCode.A, KeyCode.ESCAPE)) {
                    key(KeyEvent.KEY_PRESSED, code, false);
                    key(KeyEvent.KEY_RELEASED, code, false);
                }
                key(KeyEvent.KEY_PRESSED, KeyCode.SPACE, true);
                key(KeyEvent.KEY_RELEASED, KeyCode.SPACE, true);
                return null;
            });
            Thread.sleep(300);
            assertEquals(1, opened.get());
            assertTrue(message().contains("codice 0"), message());

            Fx.call(() -> {
                var ended = pane.view();
                key(KeyEvent.KEY_PRESSED, KeyCode.SPACE, false);
                fire(new KeyEvent(KeyEvent.KEY_TYPED, " ", "", KeyCode.UNDEFINED, false, false, false, false));
                assertEquals(ended, pane.view(), "reconnected before the key was released");
                key(KeyEvent.KEY_RELEASED, KeyCode.SPACE, false);
                return null;
            });
            awaitText("pronto");
            assertEquals(2, opened.get());
            assertEquals("", message());
            Fx.call(() -> {
                // In an open session, Space is a normal key.
                key(KeyEvent.KEY_PRESSED, KeyCode.SPACE, false);
                fire(new KeyEvent(KeyEvent.KEY_TYPED, " ", "", KeyCode.UNDEFINED, false, false, false, false));
                key(KeyEvent.KEY_RELEASED, KeyCode.SPACE, false);
                return pane.view().sendText("x");
            });
            assertTrue(Fx.waitUntil(() -> read(captured).endsWith("x"), 15_000), read(captured));
            assertEquals(" x", read(captured));
            assertEquals(2, opened.get());
        } finally {
            Files.deleteIfExists(captured);
        }
    }

    /** As when the connection is lost while an editor is open. */
    @Test
    void theFinalMessageLeavesFullScreenPrograms() throws Exception {
        show(connection((columns, rows) -> run(columns, rows, "/bin/sh", "-c",
                "echo riga normale; printf '\\033[?1049h\\033[2J\\033[?1000h\\033[?1006h\\033[10;20Hschermo intero'")));
        assertTrue(waitForMessage("codice 0"), "message: " + message());
        awaitText("riga normale\n\n SSH  web: sessione chiusa\nPremi Spazio per riconnetterti");
        assertEquals(0, count("schermo intero"));
        assertFalse(Fx.call(() -> pane.view().isMouseTrackingEnabled()));
        Fx.save(Fx.snapshot(pane), "pane-disconnected-full-screen");
    }

    @Test
    void spaceDoesNotRestartLocalTerminals() throws Exception {
        var opened = new AtomicInteger();
        show((columns, rows, _) -> {
            opened.incrementAndGet();
            return run(columns, rows, "/bin/sh", "-c", "echo fine");
        });
        assertTrue(waitForMessage("codice 0"), "message: " + message());
        Fx.call(() -> {
            key(KeyEvent.KEY_PRESSED, KeyCode.SPACE, false);
            key(KeyEvent.KEY_RELEASED, KeyCode.SPACE, false);
            return null;
        });
        Thread.sleep(300);
        assertEquals(1, opened.get());
        assertEquals(0, count("sessione chiusa"));
        assertFalse(message().contains("Spazio"), message());
    }

    /** The program must neither be interrupted nor lose its exit code. */
    @Test
    void waitsForProgramsThatCloseTheirOutputBeforeEnding() throws Exception {
        show((columns, rows, _) -> run(columns, rows, "/bin/sh", "-c",
                "exec </dev/null >/dev/null 2>&1; sleep 0.2; exit 4"));
        assertTrue(Fx.waitUntil(() -> !message().isEmpty(), 10_000), "the end was not reported");
        assertTrue(message().contains("codice 4"), message());
    }

    @Test
    void reportsStartupFailure() throws Exception {
        show((_, _, _) -> {
            throw new IOException("shell non trovata");
        });
        assertTrue(waitForMessage("shell non trovata"), "message: " + message());
    }

    @Test
    void closingWhileOpeningDoesNotLeakTheProcess() throws Exception {
        var opening = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        show((columns, rows, _) -> {
            opening.countDown();
            // Ignore the interrupt from close(), like a blocking native call would.
            while (true) {
                try {
                    proceed.await();
                    break;
                } catch (InterruptedException _) {
                    // keep waiting
                }
            }
            return run(columns, rows, "/bin/sleep", "300");
        });
        assertTrue(opening.await(5, java.util.concurrent.TimeUnit.SECONDS));
        Fx.call(() -> {
            pane.close();
            return null;
        });
        proceed.countDown();

        assertTrue(Fx.waitUntil(() -> terminal.get() != null, 15_000), "never opened");
        assertTrue(Fx.waitUntil(() -> !alive(terminal.get().pid()), 15_000), "process leaked");
    }

    @Test
    void sendsItalianCharactersComposedTextAndControlKeys() throws Exception {
        var captured = Files.createTempFile("tessilla-input", ".bin");
        try {
            // Created again after "stty". Before that, Ctrl+C would end the shell.
            Files.delete(captured);
            show((columns, rows, _) -> run(columns, rows, "/bin/sh", "-c",
                    "stty raw -echo; printf ready; exec cat > \"$0\"", captured.toString()));
            waitForDrawing();
            assertTrue(Fx.waitUntil(() -> Files.exists(captured), 15_000), "the program did not start");
            Fx.call(() -> {
                for (var character : List.of("è", "à", "ò", "ù", "ì", "é", "ç", "@", "#", "€", "{", "~")) {
                    fire(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.UNDEFINED, false, false, false, false));
                    fire(new KeyEvent(KeyEvent.KEY_TYPED, character, "", KeyCode.UNDEFINED,
                            false, false, false, false));
                }
                fire(new InputMethodEvent(InputMethodEvent.INPUT_METHOD_TEXT_CHANGED, List.of(), "ê", 0));
                fire(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.C, false, true, false, false));
                fire(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.UP, false, false, false, false));
                return null;
            });
            var expected = "èàòùìéç@#€{~ê\u0003\u001b[A";
            Fx.waitUntil(() -> read(captured).length() >= expected.length(), 15_000);
            assertEquals(expected, read(captured));
        } finally {
            Files.deleteIfExists(captured);
        }
    }

    @Test
    void drawsFullScreenProgramAndFollowsWindowSize() throws Exception {
        show((columns, rows, _) -> run(columns, rows, "htop"));
        waitForDrawing();
        Thread.sleep(800);
        Fx.save(Fx.snapshot(pane), "htop-before");
        var before = Fx.call(() -> pane.view().getTerminalSize());

        Fx.call(() -> {
            stage.setWidth(1300);
            stage.setHeight(800);
            return null;
        });
        assertTrue(Fx.waitUntil(() -> !before.equals(terminal.get().size())
                && terminal.get().size().equals(pane.view().getTerminalSize()), 15_000), "size not propagated");
        Thread.sleep(1_800);
        Fx.save(Fx.snapshot(pane), "htop-after");
        assertNotEquals(before, terminal.get().size());
    }

    @Test
    void handlesLongOutputAndUnicode() throws Exception {
        long start = System.nanoTime();
        show((columns, rows, _) -> run(columns, rows, "/bin/sh", "-c",
                "seq 1 200000; printf 'città €  🚀 👩‍💻 日本語  │─┐\\n\\033[1mgrassetto\\033[0m "
                        + "\\033[3mcorsivo\\033[0m \\033[38;2;255;120;0mtruecolor\\033[0m \\033[32mverde\\033[0m\\n'"));
        assertTrue(waitForMessage("codice 0"), "message: " + message());
        System.out.printf("200000 lines in %d ms%n", (System.nanoTime() - start) / 1_000_000);
        Fx.save(Fx.snapshot(pane), "long-output");
        assertTrue(Fx.call(() -> pane.view().scrollViewportToTop()), "no scrollback");
        Fx.save(Fx.snapshot(pane), "long-output-top");
    }

    @Test
    void lessRunsOnAlternateScreenAndQuits() throws Exception {
        show((columns, rows, _) -> run(columns, rows, "/usr/bin/less", "/etc/services"));
        waitForDrawing();
        Thread.sleep(300);
        Fx.save(Fx.snapshot(pane), "less");
        Fx.call(() -> pane.view().sendText("q"));
        assertTrue(waitForMessage("codice 0"), "message: " + message());
    }

    @Test
    void shiftGivesTheMouseBackForLinksAndSelection() throws Exception {
        var captured = Files.createTempFile("tessilla-input", ".bin");
        try {
            Files.delete(captured);
            var opened = new java.util.concurrent.CopyOnWriteArrayList<String>();
            show((columns, rows, _) -> run(columns, rows, "/bin/sh", "-c",
                    "stty raw -echo; printf '\\033[?1000h\\033[?1006hhttps://example.test/login?code=1 fine';"
                            + " exec cat > \"$0\"", captured.toString()));
            Fx.call(() -> {
                pane.setBrowser(opened::add);
                return null;
            });
            waitForDrawing();
            awaitText("https://example.test/login?code=1");
            assertTrue(Fx.waitUntil(() -> Files.exists(captured) && tracking(), 15_000), "the program uses the mouse");

            // Without Shift, the program gets the clicks, except those on a link, which opens.
            click(36, false);
            // The columns of the test are approximate: only the row and the button matter.
            assertTrue(Fx.waitUntil(() -> read(captured).matches("(?s).*\u001b\\[<0;\\d+;1M.*"), 15_000),
                    read(captured));
            int seen = read(captured).length();
            assertEquals(List.of(), opened);
            assertTrue(TerminalLinks.available(), "GhosttyFX has changed: see TerminalLinks");
            mouse(MouseEvent.MOUSE_MOVED, 3, false, 0);
            assertEquals(Optional.of("https://example.test/login?code=1"), Fx.call(() -> pane.hoveredLink()));
            assertTrue(Fx.waitUntil(() -> {
                try {
                    return Fx.call(() -> pane.view().getCursor()) == javafx.scene.Cursor.HAND;
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }, 15_000), "the pointer must show the link");
            click(3, false);
            assertEquals(List.of("https://example.test/login?code=1"), opened);
            // A drag that starts on the link opens nothing, and does not reach the program either.
            mouse(MouseEvent.MOUSE_PRESSED, 3, false, 1);
            mouse(MouseEvent.MOUSE_DRAGGED, 36, false, 1);
            mouse(MouseEvent.MOUSE_RELEASED, 36, false, 1);
            mouse(MouseEvent.MOUSE_MOVED, 36, false, 0);
            assertEquals(Optional.empty(), Fx.call(() -> pane.hoveredLink()));
            Thread.sleep(200);
            assertEquals(seen, read(captured).length(), "the program saw the click on the link: " + read(captured));
            opened.clear();

            fxKey(KeyEvent.KEY_PRESSED, KeyCode.SHIFT, false);
            assertTrue(Fx.waitUntil(() -> !tracking(), 15_000), "Shift must give the mouse to the terminal");
            mouse(MouseEvent.MOUSE_MOVED, 3, true, 0);
            assertEquals(Optional.of("https://example.test/login?code=1"), Fx.call(() -> pane.hoveredLink()));
            click(3, true);
            assertEquals(List.of("https://example.test/login?code=1"), opened);

            // A selection keeps the mouse until the button is released, even without Shift.
            mouse(MouseEvent.MOUSE_PRESSED, 0, true, 1);
            mouse(MouseEvent.MOUSE_DRAGGED, 4, true, 1);
            fxKey(KeyEvent.KEY_RELEASED, KeyCode.SHIFT, false);
            mouse(MouseEvent.MOUSE_DRAGGED, 7, false, 1);
            Thread.sleep(200);
            assertFalse(tracking(), "the program would get only the end of the drag");
            mouse(MouseEvent.MOUSE_RELEASED, 7, false, 1);
            assertTrue(Fx.waitUntil(this::tracking, 15_000), "the program must get the mouse back");
            assertTrue(Fx.call(() -> pane.canCopy()));
            Fx.call(() -> {
                pane.copy();
                return null;
            });
            assertEquals("https://", Fx.call(() -> Clipboard.getSystemClipboard().getString()));
            Thread.sleep(200);
            assertEquals(seen, read(captured).length(), "the program saw nothing: " + read(captured));
            assertEquals(List.of("https://example.test/login?code=1"), opened);
        } finally {
            Files.deleteIfExists(captured);
        }
    }

    @Test
    void opensOnlyWebAddresses() throws Exception {
        var opened = new java.util.concurrent.CopyOnWriteArrayList<String>();
        show((columns, rows, _) -> run(columns, rows, "/bin/sh", "-c", "exec cat > /dev/null"));
        Fx.call(() -> {
            pane.setBrowser(opened::add);
            for (var link : List.of("https://a.test", "HTTP://b.test/x", "file:///etc/passwd", "ssh://c.test",
                    "javascript:alert(1)", "/tmp/x", "non è un link")) {
                pane.openLink(link);
            }
            return null;
        });
        assertEquals(List.of("https://a.test", "HTTP://b.test/x"), opened);
    }

    @Test
    void textCopiedByTheProgramCanBePastedBack() throws Exception {
        var captured = Files.createTempFile("tessilla-input", ".bin");
        try {
            Files.delete(captured);
            Fx.call(() -> {
                Clipboard.getSystemClipboard().clear();
                return null;
            });
            // As the login of Claude Code: "c" copies the address, then a code is pasted.
            show((columns, rows, _) -> run(columns, rows, "/bin/sh", "-c",
                    "stty raw -echo; printf '\\033[?2004h\\033]52;c;%s\\007pronto' \"$(printf 'codice-123' | base64)\";"
                            + " exec cat > \"$0\"", captured.toString()));
            waitForDrawing();
            assertTrue(Fx.waitUntil(() -> Files.exists(captured) && "codice-123".equals(clipboard()), 15_000),
                    "copied: " + clipboard());
            fxKey(KeyEvent.KEY_PRESSED, KeyCode.V, true);
            assertTrue(Fx.waitUntil(() -> read(captured).equals("\u001b[200~codice-123\u001b[201~"), 15_000),
                    read(captured));
        } finally {
            Files.deleteIfExists(captured);
        }
    }

    private void fxKey(javafx.event.EventType<KeyEvent> type, KeyCode code, boolean ctrl) throws Exception {
        Fx.call(() -> {
            key(type, code, ctrl);
            return null;
        });
    }

    private String clipboard() {
        try {
            return Fx.call(() -> Clipboard.getSystemClipboard().getString());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean tracking() {
        try {
            return Fx.call(() -> pane.view().isMouseTrackingEnabled());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void click(int column, boolean shift) throws Exception {
        mouse(MouseEvent.MOUSE_PRESSED, column, shift, 1);
        mouse(MouseEvent.MOUSE_RELEASED, column, shift, 1);
        mouse(MouseEvent.MOUSE_CLICKED, column, shift, 1);
    }

    /** An event of the mouse on a column of the first row. */
    private void mouse(javafx.event.EventType<MouseEvent> type, int column, boolean shift, int clicks)
            throws Exception {
        Fx.call(() -> {
            var view = pane.view();
            var sample = new javafx.scene.text.Text("MMMMMMMMMM");
            sample.setFont(view.getFont());
            double width = sample.getLayoutBounds().getWidth() / 10;
            double height = view.getHeight() / view.getTerminalSize().rows();
            var point = view.localToScene((column + 0.5) * width, height / 2);
            boolean down = type == MouseEvent.MOUSE_PRESSED || type == MouseEvent.MOUSE_DRAGGED;
            var button = type == MouseEvent.MOUSE_MOVED ? MouseButton.NONE : MouseButton.PRIMARY;
            fire(new MouseEvent(type, point.getX(), point.getY(), 0, 0, button, clicks, shift, false, false, false,
                    down, false, false, false, false, type != MouseEvent.MOUSE_DRAGGED, null));
            return null;
        });
    }

    private void show(TerminalSession.Factory factory) throws Exception {
        Fx.call(() -> {
            pane = new TerminalPane(factory, Appearance.defaults(), () -> { });
            stage = new Stage();
            input = new IsolatedInput(stage);
            stage.setTitle("Tessilla UI test");
            stage.setScene(themes.install(new Scene(pane, 1000, 640)));
            stage.show();
            pane.requestFocus();
            return null;
        });
    }

    /** Opens a local program as if it were a connection. */
    @FunctionalInterface
    private interface Opener {
        TerminalSession open(int columns, int rows) throws IOException;
    }

    /** The title has a control character, which must not reach the terminal. */
    private static TerminalSession.Factory connection(Opener opener) {
        return new TerminalSession.Factory() {
            @Override
            public TerminalSession open(int columns, int rows, UserPrompts prompts) throws IOException {
                return opener.open(columns, rows);
            }

            @Override
            public String title() {
                return "we\u001bb";
            }

            @Override
            public boolean reconnects() {
                return true;
            }
        };
    }

    private void key(javafx.event.EventType<KeyEvent> type, KeyCode code, boolean ctrl) {
        fire(new KeyEvent(type, "", "", code, false, ctrl, false, false));
    }

    private int count(String text) throws Exception {
        return Fx.call(() -> TerminalText.count(pane.view(), text));
    }

    private void awaitText(String text) throws Exception {
        assertTrue(Fx.waitUntil(() -> {
            try {
                return count(text) > 0;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, 15_000), "missing " + text);
    }

    private LocalTerminal run(int columns, int rows, String... command) throws IOException {
        var opened = LocalTerminal.open(List.of(command), columns, rows);
        terminal.set(opened);
        return opened;
    }

    private void waitForDrawing() throws Exception {
        assertTrue(Fx.waitUntil(() -> {
            try {
                return Fx.call(() -> pane.view().getTerminalState()) instanceof TerminalState.Running
                        && Fx.drawnPixels(Fx.snapshot(pane)) > 100;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, 15_000), "nothing was drawn");
    }

    private void fire(Event event) {
        input.send(pane.view(), event);
    }

    private boolean waitForMessage(String text) throws Exception {
        return Fx.waitUntil(() -> message().contains(text), 15_000);
    }

    private String message() {
        try {
            return Fx.call(() -> pane.lookup(".session-ended .label") instanceof Label label ? label.getText() : "");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean alive(long pid) {
        return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            return "";
        }
    }
}
