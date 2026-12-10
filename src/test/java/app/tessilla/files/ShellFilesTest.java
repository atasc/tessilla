package app.tessilla.files;

import app.tessilla.files.Transfer.Conflict;
import app.tessilla.files.Transfer.State;
import app.tessilla.settings.Settings;
import app.tessilla.ssh.AuthMethod;
import app.tessilla.ssh.ConnectionSpec;
import app.tessilla.ssh.KnownHosts;
import app.tessilla.ssh.SshEnvironment;
import app.tessilla.ssh.SshHost;
import app.tessilla.ssh.SshRoute;
import app.tessilla.ssh.SshSetup;
import app.tessilla.ssh.SshTerminal;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.testing.FakePrompts;
import app.tessilla.testing.Fx;
import app.tessilla.testing.OpenSshServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What is special about files handled by a shell, with a real OpenSSH server. Real use of
 * {@code sudo} needs changes to the system, so a script takes its place: it starts another shell,
 * in another folder and with another environment.
 */
@Timeout(90)
class ShellFilesTest {

    @TempDir
    Path directory;

    private final List<AutoCloseable> resources = new ArrayList<>();
    private Path local;
    private Path remote;
    private OpenSshServer server;

    @BeforeEach
    void setUp() throws Exception {
        local = Files.createDirectory(directory.resolve("local"));
        remote = Files.createDirectory(directory.resolve("remote"));
        server = new OpenSshServer(directory);
        resources.add(server);
    }

    @AfterEach
    void tearDown() throws Exception {
        for (var resource : resources.reversed()) {
            resource.close();
        }
    }

    /** Both the commands and scp must run inside the shell that the command starts. */
    @ParameterizedTest
    @ValueSource(strings = {"/bin/dash", "/bin/bash", "/bin/bash -l", "/usr/bin/zsh", "/usr/bin/fish"})
    void everythingRunsInTheShellStartedByTheCommand(String shell) throws Exception {
        Assumptions.assumeTrue(Files.isExecutable(Path.of(shell.split(" ")[0])), shell);
        var bin = Files.createDirectory(directory.resolve("bin"));
        var log = directory.resolve("scp.log");
        script(bin.resolve("scp"), "echo \"$ROLE\" >> '" + log + "'\nexec /usr/bin/scp \"$@\"");
        var start = script(directory.resolve("diventa"), """
                echo "Benvenuto"
                echo "avviso" >&2
                cd '%s' || exit 1
                export ROLE=amministratore PATH='%s':"$PATH"
                printf 'riga non finita'
                exec %s""".formatted(remote, bin, shell));
        var session = connect(start.toString(), "");
        Files.writeString(remote.resolve("a.txt"), "dal server");
        try (var files = open(session)) {
            assertEquals(remote.toRealPath().toString(), files.home());
            var file = files.list(files.home()).getFirst();
            assertEquals("a.txt", file.name());
            assertEquals(System.getProperty("user.name"), file.owner());

            var queue = register(new TransferQueue(session.files().orElseThrow(), PartialFiles.inMemory(), Settings.DEFAULT_TRANSFERS));
            done(queue.download(List.of(file), local, Conflict.SKIP));
            assertEquals("dal server", Files.readString(local.resolve("a.txt")));
            done(queue.upload(List.of(Files.writeString(local.resolve("b.txt"), "da qui")),
                    files.home(), Conflict.SKIP));
            assertEquals("da qui", Files.readString(remote.resolve("b.txt")));
        }
        assertEquals(List.of("amministratore", "amministratore"), Files.readAllLines(log));
    }

    /** Names chosen by others must never become commands, options, or the end of an answer. */
    @Test
    void namesAreNeverInterpreted() throws Exception {
        var names = List.of("-rf", "a'b", "a\"b", "$(touch creato)", "`touch creato`", "; touch creato", "*",
                "riga\nnuova", "tab\tqui", "\\n", " spazi ", "tessilla-x 0", "\ntessilla-x 0\n", "città 🚀", "%s");
        var tree = Files.createDirectory(local.resolve("strani"));
        for (var name : names) {
            Files.writeString(tree.resolve(name), name);
        }
        var session = connect("", "");
        var queue = register(new TransferQueue(session.files().orElseThrow(), PartialFiles.inMemory(), Settings.DEFAULT_TRANSFERS));
        done(queue.upload(List.of(tree), remote.toString(), Conflict.SKIP));
        var sent = remote.resolve("strani");
        for (var name : names) {
            assertEquals(name, Files.readString(sent.resolve(name)));
        }
        try (var files = open(session)) {
            var listed = files.list(sent.toString());
            assertEquals(names.stream().sorted().toList(), listed.stream().map(RemoteFile::name).sorted().toList());
            var back = Files.createDirectory(local.resolve("ritorno"));
            done(queue.download(listed, back, Conflict.SKIP));
            for (var file : listed) {
                assertEquals(file.name(), Files.readString(back.resolve(file.name())));
                files.rename(file, file.name() + "2");
                files.delete(files.find(file.path() + "2").orElseThrow());
            }
            assertEquals(List.of(), files.list(sent.toString()));
            assertThrows(FilesException.class, () -> files.makeFolder("-p"));
            assertThrows(FilesException.class, () -> files.list("relativa"));
        }
        try (var found = Files.walk(directory)) {
            assertTrue(found.noneMatch(file -> file.getFileName().toString().equals("creato")), "a name was run");
        }
    }

    @Test
    void describesLinksPermissionsAndNamesThatCannotBeUsed() throws Exception {
        var target = Files.writeString(remote.resolve("vero"), "12345");
        Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-r-----"));
        Files.createSymbolicLink(remote.resolve("collegato"), Path.of("vero"));
        Files.createSymbolicLink(remote.resolve("rotto"), Path.of("manca"));
        Files.createSymbolicLink(remote.resolve("ciclo"), Path.of("ciclo"));
        new ProcessBuilder("/bin/bash", "-c", "touch $'\\xff\\xfe'").directory(remote.toFile()).start().waitFor();
        try (var files = open(connect("", ""))) {
            var listed = files.list(remote.toString());
            assertEquals(List.of("ciclo", "collegato", "rotto", "vero"),
                    listed.stream().map(RemoteFile::name).sorted().toList());
            var link = files.find(remote.resolve("collegato").toString()).orElseThrow();
            assertTrue(listed.contains(link), "both ways must give the same description");
            assertTrue(link.link() && link.regular());
            assertEquals(5, link.size());
            assertEquals(0640, link.permissions(), "the permissions of a link would let everybody in");
            var broken = files.find(remote.resolve("rotto").toString()).orElseThrow();
            assertTrue(broken.link() && !broken.regular() && !broken.folder());
            assertEquals(Optional.empty(), files.find(remote.resolve("manca").toString()));
            assertEquals(target.toRealPath().toString(), files.resolve(remote.resolve("collegato").toString()));

            files.delete(link);
            assertEquals("12345", Files.readString(target));
        }
    }

    @Test
    void neverOverwritesByMistakeAndKeepsTheGroup() throws Exception {
        try (var files = open(connect("", ""))) {
            var existing = Files.writeString(remote.resolve("esiste"), "vecchio");
            var temporary = Files.writeString(remote.resolve("nuovo"), "nuovo");
            assertTrue(assertThrows(FilesException.class, () -> files.create(existing.toString(), 1))
                    .getMessage().startsWith("Esiste già"));
            assertTrue(assertThrows(FilesException.class,
                    () -> files.publish(temporary.toString(), existing.toString()))
                    .getMessage().startsWith("Esiste già"));
            assertEquals("vecchio", Files.readString(existing));
            files.publish(temporary.toString(), remote.resolve("libero").toString());
            assertEquals("nuovo", Files.readString(remote.resolve("libero")));
            assertFalse(Files.exists(temporary));

            // A file that another user could read while it is written would be a leak.
            try (var output = files.create(remote.resolve("segreto").toString(), 3)) {
                assertEquals("rw-------", PosixFilePermissions.toString(
                        Files.getPosixFilePermissions(remote.resolve("segreto"))));
                output.write("abc".getBytes(UTF_8));
            }
            assertEquals("abc", Files.readString(remote.resolve("segreto")));

            // Changing the owner needs root, but the group only needs to be one of the user's.
            var groups = new String(new ProcessBuilder("id", "-G").start().getInputStream().readAllBytes(), UTF_8)
                    .strip().split(" ");
            Assumptions.assumeTrue(groups.length > 1, "the user has only one group");
            assertEquals(0, new ProcessBuilder("chgrp", groups[1], existing.toString()).start().waitFor());
            files.publishOver(remote.resolve("segreto").toString(), existing.toString());
            assertEquals("abc", Files.readString(existing));
            assertEquals(groups[1], Files.getAttribute(existing, "unix:gid", LinkOption.NOFOLLOW_LINKS).toString());
        }
    }

    @Test
    void transfersOfTheWrongSizeFailAndLeaveNothingBehind() throws Exception {
        var session = connect("", "");
        for (int size : new int[]{1, 5}) {
            try (var files = open(session)) {
                var output = files.create(remote.resolve("parziale" + size).toString(), size);
                assertThrows(IOException.class, () -> {
                    try (output) {
                        output.write("abc".getBytes(UTF_8));
                    }
                });
                assertFalse(files.isOpen(), "scp could still be waiting, so the shell cannot be used");
            }
        }
        // A new channel still works.
        try (var files = open(session)) {
            Files.writeString(remote.resolve("intero"), "tutto");
            try (var input = files.read(remote.resolve("intero").toString())) {
                assertEquals("tutto", new String(input.readAllBytes(), UTF_8));
            }
            assertTrue(files.isOpen());
            try (var input = files.read(remote.resolve("intero").toString())) {
                assertEquals('t', input.read());
                assertThrows(IllegalStateException.class, () -> files.list(remote.toString()));
            }
            assertFalse(files.isOpen());
        }
    }

    @Test
    void explainsProblemsOfFiles() throws Exception {
        Assumptions.assumeFalse("root".equals(System.getProperty("user.name")), "root can read everything");
        var secret = Files.writeString(remote.resolve("chiuso"), "x");
        Files.setPosixFilePermissions(secret, PosixFilePermissions.fromString("---------"));
        var folder = Files.createDirectory(remote.resolve("cartella"));
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("---------"));
        var session = connect("", "");
        try (var files = open(session)) {
            assertProblem("Permesso negato", () -> files.list(folder.toString()));
            assertProblem("Permesso negato", () -> files.create(folder.resolve("x").toString(), 1));
            assertProblem("Permesso negato", () -> files.find(folder.resolve("x").toString()));
            assertProblem("Non è una cartella", () -> files.list(secret.toString()));
            assertProblem("Non esiste", () -> files.resolve(remote.resolve("manca").toString()));
            assertProblem("Permesso negato", () -> files.read(secret.toString()));
        } finally {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void explainsWhyTheShellDidNotStart() throws Exception {
        var sudo = script(directory.resolve("sudo"),
                "echo 'sudo: a terminal is required to read the password' >&2\nexit 1");
        var message = problem(sudo + " su -");
        assertTrue(message.contains("terminal is required") && message.contains("NOPASSWD"), message);
        assertTrue(problem("/bin/comando-che-manca").contains("comando-che-manca"));
        var bare = Files.createDirectory(directory.resolve("poco"));
        var without = script(directory.resolve("senza-scp"), "PATH='" + bare + "' exec /bin/sh");
        assertTrue(problem(without.toString()).contains("manca il comando scp"));
    }

    @Test
    void shellsEndWithTheirChannel() throws Exception {
        var pid = directory.resolve("pid");
        var start = script(directory.resolve("avvia"), "echo $$ > '" + pid + "'\nexec /bin/bash");
        var session = connect(start.toString(), "");
        long number;
        try (var files = open(session)) {
            files.home();
            number = Long.parseLong(Files.readString(pid).strip());
            assertTrue(ProcessHandle.of(number).isPresent());
        }
        assertTrue(Fx.waitUntil(() -> ProcessHandle.of(number).isEmpty(), 5_000), "the shell is still running");
        assertTrue(session.busy(), "the terminal must stay connected");
    }

    @Test
    void terminalsStartWithTheCommandOfTheHost() throws Exception {
        var session = connect("", "echo INI''ZIO; cd / && pwd");
        var text = new StringBuilder();
        var output = session.output();
        var reader = Thread.ofVirtual().start(() -> {
            var buffer = new byte[4096];
            try {
                for (int read = output.read(buffer); read >= 0; read = output.read(buffer)) {
                    synchronized (text) {
                        text.append(new String(buffer, 0, read, UTF_8));
                    }
                }
            } catch (IOException _) {
                // The session was closed.
            }
        });
        assertTrue(Fx.waitUntil(() -> {
            synchronized (text) {
                return text.toString().contains("INIZIO\r\n/\r\n");
            }
        }, 10_000), () -> "output: " + text);
        assertTrue(session.busy(), "the shell must stay open");
        session.close();
        reader.join(5_000);
    }

    @Test
    void commandsHaveOneLine() {
        assertEquals("sudo su -", new FileAccess(FileAccess.Protocol.SCP, "  sudo su -  ").shell());
        assertEquals(FileAccess.SFTP, new FileAccess(null, null));
        assertThrows(IllegalArgumentException.class, () -> FileAccess.oneLine("a\nb"));
        assertThrows(IllegalArgumentException.class, () -> FileAccess.oneLine("a\u0003b"));
        assertEquals("'a'\\''b $x'", ShellFiles.quote("a'b $x"));
    }

    // --- Helpers ---

    private interface Action {
        void run() throws Exception;
    }

    private static void assertProblem(String start, Action action) {
        var message = assertThrows(FilesException.class, action::run).getMessage();
        assertTrue(message.startsWith(start), message);
    }

    private String problem(String command) throws Exception {
        var session = connect(command, "");
        return assertThrows(FilesException.class, () -> open(session)).getMessage();
    }

    private static Path script(Path file, String text) throws IOException {
        Files.writeString(file, "#!/bin/bash\n" + text + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    private static RemoteFiles open(TerminalSession session) throws IOException {
        return session.files().orElseThrow().open();
    }

    private static void done(Transfer transfer) throws InterruptedException {
        assertTrue(Fx.waitUntil(() -> transfer.progress().finished(), 40_000), "not finished");
        assertEquals(State.DONE, transfer.progress().state(), transfer.progress().message());
    }

    private <T extends AutoCloseable> T register(T resource) {
        resources.add(resource);
        return resource;
    }

    private TerminalSession connect(String shell, String startCommand) throws Exception {
        var host = new SshHost("127.0.0.1", server.port(), System.getProperty("user.name"),
                AuthMethod.KEY, Optional.of(server.key()));
        var environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
        return register(SshTerminal.configured(_ -> new SshSetup(ConnectionSpec.separate(SshRoute.direct(host)),
                new FileAccess(FileAccess.Protocol.SCP, shell), startCommand), environment, "", "")
                .open(80, 24, FakePrompts.answering("")));
    }
}
