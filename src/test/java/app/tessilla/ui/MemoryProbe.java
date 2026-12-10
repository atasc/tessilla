package app.tessilla.ui;

import app.tessilla.terminal.Appearance;
import app.tessilla.terminal.LocalTerminal;
import app.tessilla.testing.Fx;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Measures what a terminal costs in memory. It asserts nothing and prints a table, so it is not
 * part of the suite: run one of its methods by hand after changing anything in the way the output
 * reaches the screen, or the options in {@code RuntimeArguments.MEMORY_OPTIONS}.
 *
 * <pre>./gradlew test --tests '*MemoryProbe.doesTheCostAddUpPerTerminal*' -PtestHeap=768m --rerun-tasks</pre>
 *
 * The numbers are in the standard output of the test, in
 * {@code build/test-results/test/TEST-app.tessilla.ui.MemoryProbe.xml}.
 */
@Disabled("a measuring tool, run by hand")
@Timeout(300)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class MemoryProbe {

    private static final int TERMINALS = 8;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    private static long rssMb() throws Exception {
        for (var line : Files.readAllLines(Path.of("/proc/self/status"))) {
            if (line.startsWith("VmRSS:")) {
                return Long.parseLong(line.replaceAll("\\D+", "")) / 1024;
            }
        }
        return -1;
    }

    private static long heapMb() {
        System.gc();
        var runtime = Runtime.getRuntime();
        return (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024);
    }

    private static void report(String what) throws Exception {
        Thread.sleep(700);
        System.out.printf("PROBE %-28s RSS %5d MB   heap %4d/%4d MB   %s%n",
                what, rssMb(), heapMb(), Runtime.getRuntime().totalMemory() / (1024 * 1024), anon());
    }

    /** The biggest anonymous mappings, which is where a native allocator keeps its memory. */
    private static String anon() throws Exception {
        long heapRss = 0;
        long anonRss = 0;
        long fileRss = 0;
        String name = "";
        for (var line : Files.readAllLines(Path.of("/proc/self/smaps"))) {
            if (!line.startsWith("Rss:")) {
                if (line.contains("-") && line.contains(" ")) {
                    var parts = line.trim().split("\\s+");
                    name = parts.length > 5 ? parts[5] : "[anon]";
                }
                continue;
            }
            long kb = Long.parseLong(line.replaceAll("\\D+", ""));
            if (name.equals("[heap]")) {
                heapRss += kb;
            } else if (name.equals("[anon]") || name.startsWith("[anon")) {
                anonRss += kb;
            } else {
                fileRss += kb;
            }
        }
        return String.format("brk %4dMB  anon %5dMB  file %4dMB", heapRss / 1024, anonRss / 1024, fileRss / 1024);
    }

    private TerminalPane heavy(Themes themes, int lines) throws Exception {
        var command = "i=0; while [ $i -lt " + lines + " ]; do "
                + "printf '%s\\n' '....:....1....:....2....:....3....:....4....:....5....:....6....:....7....:....8'; "
                + "i=$((i+1)); done; exec cat";
        var holder = new ArrayList<TerminalPane>();
        Fx.run(() -> {
            var pane = new TerminalPane((columns, rows, _) ->
                    LocalTerminal.open(List.of("/bin/sh", "-c", command), columns, rows),
                    Appearance.defaults(), () -> { });
            var stage = new Stage();
            stage.setScene(themes.install(new Scene(pane, 1000, 640)));
            stage.show();
            holder.add(pane);
        });
        return holder.getFirst();
    }

    @Test
    void doesTheCostAddUpPerTerminal() throws Exception {
        var themes = new Themes();
        report("toolkit started");

        var quiet = heavy(themes, 0);
        Thread.sleep(2000);
        report("1 quiet terminal");

        var open = new ArrayList<TerminalPane>();
        for (int number = 1; number <= 4; number++) {
            open.add(heavy(themes, 300000));
            Thread.sleep(4000);
            report(number + " busy terminal(s)");
        }
        for (var pane : open) {
            Fx.run(pane::close);
        }
        Thread.sleep(2000);
        report("busy ones closed");

        var again = heavy(themes, 300000);
        Thread.sleep(4000);
        report("a new busy one");
        Fx.run(again::close);
        Fx.run(quiet::close);
    }

    @Test
    void whatOutputCosts() throws Exception {
        var themes = new Themes();
        report("toolkit started");
        // Lines of about eighty characters, as a program that writes a lot produces.
        var command = "i=0; while [ $i -lt 400000 ]; do "
                + "printf '%s\\n' '....:....1....:....2....:....3....:....4....:....5....:....6....:....7....:....8'; "
                + "i=$((i+1)); done; exec cat";
        var holder = new ArrayList<TerminalPane>();
        Fx.run(() -> {
            var pane = new TerminalPane((columns, rows, _) ->
                    LocalTerminal.open(List.of("/bin/sh", "-c", command), columns, rows),
                    Appearance.defaults(), () -> { });
            var stage = new Stage();
            stage.setScene(themes.install(new Scene(pane, 1000, 640)));
            stage.show();
            holder.add(pane);
        });
        for (int seconds = 1; seconds <= 20; seconds++) {
            Thread.sleep(1000);
            report("after " + seconds + "s of output");
        }
        Fx.run(() -> holder.getFirst().close());
        report("closed");
    }

    @Test
    void whatATerminalCosts() throws Exception {
        var themes = new Themes();
        report("toolkit started");

        var panes = new ArrayList<TerminalPane>();
        var stages = new ArrayList<Stage>();
        for (int number = 1; number <= TERMINALS; number++) {
            int index = number;
            Fx.run(() -> {
                var pane = new TerminalPane((columns, rows, _) ->
                        LocalTerminal.open(List.of("/bin/sh", "-c", "exec cat"), columns, rows),
                        Appearance.defaults(), () -> { });
                var stage = new Stage();
                stage.setScene(themes.install(new Scene(pane, 1000, 640)));
                stage.show();
                panes.add(pane);
                stages.add(stage);
            });
            report("terminal " + index + " open");
        }

        for (int number = TERMINALS; number >= 1; number--) {
            int index = number;
            Fx.run(() -> {
                panes.get(index - 1).close();
                stages.get(index - 1).close();
            });
            report("terminal " + index + " closed");
        }
    }
}
