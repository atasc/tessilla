package app.tessilla.terminal;

import app.tessilla.testing.Fx;
import app.tessilla.testing.IsolatedInput;
import io.github.vlaaad.ghosttyfx.Terminal;
import io.github.vlaaad.ghosttyfx.TerminalState;
import io.github.vlaaad.ghosttyfx.TerminalView;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Moving a view between panes and tabs must never restart or stall its session. */
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class TerminalViewMoveTest {

    private static final int MOVES = 20;

    private final AtomicInteger opened = new AtomicInteger();
    private final AtomicLong bytesRead = new AtomicLong();
    private volatile LocalTerminal terminal;

    @Test
    @Timeout(90)
    void keepsSessionAliveAcrossMoves() throws Exception {
        Fx.start();

        var left = Fx.call(StackPane::new);
        var right = Fx.call(StackPane::new);
        var other = Fx.call(StackPane::new);
        var tabs = Fx.call(() -> new TabPane(
                new Tab("A", new SplitPane(left, right)),
                new Tab("B", other)));
        var view = Fx.call(() -> new TerminalView(this::open));
        var stage = Fx.call(() -> {
            left.getChildren().add(view);
            var window = new Stage();
            new IsolatedInput(window);
            window.setTitle("Tessilla UI test");
            window.setScene(new Scene(tabs, 1000, 640));
            window.show();
            return window;
        });

        try {
            assertTrue(Fx.waitUntil(() -> bytesRead.get() > 500, 10_000), "top produced no output");
            long pid = terminal.pid();
            var targets = List.<Pane>of(right, other, left);

            for (int move = 1; move <= MOVES; move++) {
                var target = targets.get((move - 1) % targets.size());
                var step = "move " + move;
                Fx.call(() -> {
                    ((Pane) view.getParent()).getChildren().remove(view);
                    target.getChildren().add(view);
                    tabs.getSelectionModel().select(target == other ? 1 : 0);
                    view.requestFocus();
                    return null;
                });

                assertTrue(Fx.waitUntil(() -> terminal.size().equals(view.getTerminalSize()), 15_000),
                        step + ": PTY size differs from view size");
                long before = bytesRead.get();
                assertTrue(Fx.waitUntil(() -> bytesRead.get() > before + 200, 15_000), step + ": output stalled");
                assertEquals(1, opened.get(), step + ": session reopened");
                assertEquals(pid, terminal.pid(), step);
                assertTrue(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), step + ": process died");
                assertInstanceOf(TerminalState.Running.class, Fx.call(view::getTerminalState), step);

                var image = Fx.snapshot(view);
                Fx.save(image, "move-%02d".formatted(move));
                assertTrue(Fx.drawnPixels(image) > 1_000, step + ": view is blank");
                assertTrue(Fx.call(() -> view.getScene().getFocusOwner() != null
                        && isInside(view.getScene().getFocusOwner(), view)), step + ": focus lost");
            }

            Fx.call(() -> {
                view.close();
                return null;
            });
            assertTrue(Fx.waitUntil(() -> !ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), 15_000),
                    "process survived close()");
            // The state follows the end of the process, which on a slow machine takes its time.
            assertTrue(Fx.waitUntil(() -> !(view.getTerminalState() instanceof TerminalState.Running), 15_000),
                    "the view still reports a running session");
        } finally {
            Fx.call(() -> {
                view.close();
                stage.close();
                return null;
            });
        }
    }

    private static boolean isInside(Node node, Node ancestor) {
        return node != null && (node == ancestor || isInside(node.getParent(), ancestor));
    }

    private Terminal open(int columns, int rows) throws IOException {
        opened.incrementAndGet();
        var local = LocalTerminal.open(List.of("top", "-d", "0.3"), columns, rows);
        terminal = local;
        return new CountingTerminal(local, bytesRead);
    }

    private record CountingTerminal(LocalTerminal delegate, AtomicLong bytesRead) implements Terminal {

        @Override
        public InputStream output() {
            return new FilterInputStream(delegate.output()) {
                @Override
                public int read(byte[] buffer, int offset, int length) throws IOException {
                    int read = super.read(buffer, offset, length);
                    if (read > 0) {
                        bytesRead.addAndGet(read);
                    }
                    return read;
                }
            };
        }

        @Override
        public OutputStream input() {
            return delegate.input();
        }

        @Override
        public void resize(int columns, int rows, int widthPx, int heightPx) {
            delegate.resize(columns, rows, widthPx, heightPx);
        }

        @Override
        public void close() {
            delegate.close();
        }
    }
}
