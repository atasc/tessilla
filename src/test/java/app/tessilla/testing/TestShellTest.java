package app.tessilla.testing;

import app.tessilla.terminal.LocalTerminal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests once shortened the real history of the user. */
class TestShellTest {

    @TempDir
    Path home;

    @Test
    @Timeout(20)
    void leavesTheHistoryAlone() throws Exception {
        var text = IntStream.range(0, 1_500).mapToObj(i -> "comando inventato " + i + "\n")
                .collect(Collectors.joining());
        var history = Files.writeString(home.resolve(".bash_history"), text);
        // Only for this process: the real home folder is never used here.
        var command = new ArrayList<>(List.of("/usr/bin/env", "-u", "HISTFILE", "HOME=" + home));
        command.addAll(TestShell.COMMAND);
        var terminal = LocalTerminal.open(command, 80, 24);
        Thread.ofVirtual().start(() -> {
            try {
                terminal.output().transferTo(OutputStream.nullOutputStream());
            } catch (IOException _) {
                // Expected once the terminal is closed.
            }
        });
        terminal.input().write("echo prova; touch \"$HOME/pronto\"\n".getBytes(UTF_8));
        terminal.input().flush();
        assertTrue(Fx.waitUntil(() -> Files.exists(home.resolve("pronto")), 5_000), "the shell did not start");
        long pid = terminal.pid();
        terminal.close();
        assertTrue(Fx.waitUntil(() -> ProcessHandle.of(pid).isEmpty(), 5_000));
        assertEquals(text, Files.readString(history));
    }

    @Test
    void theBuildProtectsEveryOtherShell() {
        assertEquals("", System.getenv("HISTFILE"), "run the tests with Gradle");
    }

    /** Servers open the shell of the real user, and do not pass on the environment of the tests. */
    @Test
    void everyTestServerProtectsTheHistory() throws Exception {
        try (Stream<Path> files = Files.walk(Path.of("src/test/java"))) {
            for (var file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                var source = Files.readString(file);
                if (!file.getFileName().toString().startsWith("TestShell") && source.contains("AuthorizedKeysFile")) {
                    assertTrue(source.contains("SetEnv HISTFILE=\n"), file.toString());
                }
            }
        }
    }

    /** Any other interactive shell could shorten the real history. */
    @Test
    void noTestStartsAnotherInteractiveShell() throws Exception {
        var found = new ArrayList<String>();
        try (Stream<Path> files = Files.walk(Path.of("src/test/java"))) {
            for (var file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                if (!file.getFileName().toString().startsWith("TestShell")
                        && Files.readString(file).contains("\"-i\"")) {
                    found.add(file.toString());
                }
            }
        }
        assertEquals(List.of(), found);
    }
}
