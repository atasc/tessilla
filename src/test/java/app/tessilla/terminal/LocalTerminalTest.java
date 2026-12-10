package app.tessilla.terminal;

import app.tessilla.testing.Fx;
import app.tessilla.testing.TestShell;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalTerminalTest {

    @Test
    @Timeout(10)
    void runsCommandOnPtyWithRequestedSize() throws Exception {
        try (var terminal = LocalTerminal.open(List.of("/bin/sh", "-c", "read _; stty size; echo è-ok"), 101, 37)) {
            // Wait for open() to return before the child reads its size.
            terminal.input().write('\n');
            terminal.input().flush();
            var output = new String(terminal.output().readAllBytes(), UTF_8);
            assertTrue(output.contains("37 101"), output);
            assertTrue(output.contains("è-ok"), output);
        }
    }

    @Test
    @Timeout(15)
    void closeEndsInteractiveShellAndItsJobs() throws Exception {
        var terminal = LocalTerminal.open(TestShell.COMMAND, 80, 24);
        var shell = ProcessHandle.of(terminal.pid()).orElseThrow();
        Thread.ofVirtual().start(() -> {
            try {
                terminal.output().transferTo(OutputStream.nullOutputStream());
            } catch (IOException _) {
                // Expected once the terminal is closed.
            }
        });
        terminal.input().write("sleep 300 & sleep 301\n".getBytes(UTF_8));
        terminal.input().flush();
        assertTrue(Fx.waitUntil(() -> shell.children().count() == 2, 15_000), "jobs did not start");
        var jobs = shell.children().toList();

        terminal.close();
        terminal.close();

        assertTrue(Fx.waitUntil(() -> !shell.isAlive(), 15_000), "shell survived");
        assertTrue(Fx.waitUntil(() -> jobs.stream().noneMatch(ProcessHandle::isAlive), 15_000), "jobs survived");
    }

    @Test
    @Timeout(15)
    void closeKillsProcessThatIgnoresHangup() throws Exception {
        var terminal = LocalTerminal.open(
                List.of("/bin/sh", "-c", "trap '' HUP TERM; echo ready; while :; do sleep 0.1; done"), 80, 24);
        var process = ProcessHandle.of(terminal.pid()).orElseThrow();
        var buffer = new byte[16];
        assertTrue(terminal.output().read(buffer) > 0);

        terminal.close();

        assertTrue(Fx.waitUntil(() -> !process.isAlive(), 15_000), "process survived");
    }
}
