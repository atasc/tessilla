package app.tessilla.files;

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
import app.tessilla.testing.TestServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Commands on a real server, with both protocols. */
@Timeout(90)
class ServerCommandsTest {

    private static final List<String> STRANGE =
            List.of("-n", "due  spazi", "l'apice", "$(touch colpito)", "città 🚀", "*", "a:b", "@x", "riga\nnuova");

    private enum End { CANCELLED, DISCONNECTED }

    @TempDir
    Path directory;

    private final List<AutoCloseable> resources = new ArrayList<>();
    private Path remote;
    private TerminalSession session;

    @BeforeEach
    void setUp() throws Exception {
        remote = Files.createDirectory(directory.resolve("remote")).toRealPath();
    }

    @AfterEach
    void tearDown() throws Exception {
        for (var resource : resources.reversed()) {
            resource.close();
        }
        assertTrue(Fx.waitUntil(() -> leftovers().isEmpty(), 5_000), () -> "left behind: " + leftovers());
        assertFalse(Files.exists(remote.resolve("colpito")), "a name was run as a command");
    }

    @ParameterizedTest
    @EnumSource
    void duplicatesWithoutReplacingAnything(FileAccess.Protocol protocol) throws Exception {
        connect(protocol);
        for (var name : STRANGE) {
            write(name, name);
        }
        var tree = Files.createDirectories(remote.resolve("cartella/sotto"));
        Files.writeString(tree.resolve("script"), "x");
        Files.setPosixFilePermissions(tree.resolve("script"), PosixFilePermissions.fromString("rwxr-x---"));
        Files.setLastModifiedTime(tree.resolve("script"), FileTime.from(Instant.ofEpochSecond(1_600_000_000)));
        Files.createSymbolicLink(tree.resolve("link"), Path.of("/etc/passwd"));
        Files.createSymbolicLink(remote.resolve("rotto"), Path.of("manca"));
        Files.createDirectory(remote.resolve("copie"));

        var files = list();
        var chosen = files.stream().filter(file -> !file.name().equals("copie")).toList();
        var plan = plan(chosen, "copie");
        assertEquals(STRANGE.size() + 2, plan.size());
        shell(plan.firstEntry().getKey(), shell -> {
            for (var entry : plan.entrySet()) {
                ServerCommands.duplicate(shell, entry.getKey(), entry.getValue());
            }
            return true;
        });
        for (var name : STRANGE) {
            assertEquals(name, Files.readString(remote.resolve("copie").resolve(name)));
        }
        var copied = remote.resolve("copie/cartella/sotto/script");
        assertEquals("rwxr-x---", PosixFilePermissions.toString(Files.getPosixFilePermissions(copied)));
        assertEquals(1_600_000_000, Files.getLastModifiedTime(copied).toInstant().getEpochSecond());
        assertTrue(Files.isSymbolicLink(remote.resolve("copie/cartella/sotto/link")));
        assertTrue(Files.isSymbolicLink(remote.resolve("copie/rotto")));

        // Even if something appears after the check.
        var existing = file("due  spazi");
        for (var target : List.of("copie", "rotto", "@x")) {
            assertProblem("Esiste già", () -> shell(existing, shell -> {
                ServerCommands.duplicate(shell, existing, remote + "/" + target);
                return true;
            }));
        }
        assertEquals("@x", Files.readString(remote.resolve("@x")));
        assertProblem("Non esiste", () -> shell(existing, shell -> {
            ServerCommands.duplicate(shell, existing, remote + "/manca/copia");
            return true;
        }));
    }

    @ParameterizedTest
    @EnumSource
    void choosesDestinationsBeforeAnythingChanges(FileAccess.Protocol protocol) throws Exception {
        connect(protocol);
        write("a", "a");
        write("b", "b");
        Files.createDirectories(remote.resolve("dir/dentro"));
        Files.writeString(remote.resolve("dir/b"), "altro");
        var a = file("a");
        var b = file("b");
        var dir = file("dir");
        assertEquals(remote + "/c", plan(List.of(a), "c").get(a));
        assertEquals(remote + "/dir/a", plan(List.of(a), "dir").get(a));
        assertEquals(remote + "/dir/a", plan(List.of(a), remote + "/dir//").get(a));
        assertEquals(remote + "/dir/c", plan(List.of(a), "dir/c").get(a));
        assertProblem("Esiste già", () -> plan(List.of(a, b), "dir"));
        assertProblem("Esiste già", () -> plan(List.of(a), "b"));
        assertProblem("Una cartella non può andare", () -> plan(List.of(dir), "dir"));
        assertProblem("Una cartella non può andare", () -> plan(List.of(dir), "dir/dentro/x"));
        assertProblem("La destinazione", () -> plan(List.of(a), ""));
        assertThrows(Exception.class, () -> plan(List.of(a), "dir/.."));
        assertThrows(IOException.class, () -> plan(List.of(a, b), "manca/"));

        try (var files = session.files().orElseThrow().open()) {
            files.move(a, remote + "/dir/a");
            assertEquals("a", Files.readString(remote.resolve("dir/a")));
            assertFalse(Files.exists(remote.resolve("a")));
            assertProblem("Esiste già", () -> files.move(b, remote + "/dir/b"));
            assertEquals("altro", Files.readString(remote.resolve("dir/b")));
            assertEquals("b", Files.readString(remote.resolve("b")));
            Files.createSymbolicLink(remote.resolve("rotto"), Path.of("manca"));
            assertProblem("Esiste già", () -> files.move(b, remote + "/rotto"));
            files.move(files.find(remote + "/rotto").orElseThrow(), remote + "/dir/rotto");
            assertTrue(Files.isSymbolicLink(remote.resolve("dir/rotto")));
        }
    }

    @ParameterizedTest
    @EnumSource
    void makesAndExtractsArchivesKeepingWhatExists(FileAccess.Protocol protocol) throws Exception {
        connect(protocol);
        for (var name : STRANGE) {
            write(name, name);
        }
        Files.createDirectories(remote.resolve("cartella/sotto"));
        write("cartella/sotto/file", "dentro");
        var names = list().stream().map(RemoteFile::name).toList();
        var known = file("@x");
        compress(known, names, "archivio: 1.tgz");
        assertProblem("Esiste già", () -> compress(known, names, "archivio: 1.tgz"));
        assertProblem("Non esiste", () -> compress(known, List.of("manca"), "altro.tgz"));
        assertFalse(Files.exists(remote.resolve("altro.tgz")));

        var archive = file("archivio: 1.tgz");
        var target = remote.resolve("nuova/cartella estratta");
        assertFalse(extract(archive, target));
        for (var name : STRANGE) {
            assertEquals(name, Files.readString(target.resolve(name)));
        }
        assertEquals("dentro", Files.readString(target.resolve("cartella/sotto/file")));

        Files.writeString(target.resolve("@x"), "mio");
        Files.delete(target.resolve("cartella/sotto/file"));
        assertTrue(extract(archive, target));
        assertEquals("mio", Files.readString(target.resolve("@x")));
        assertEquals("dentro", Files.readString(target.resolve("cartella/sotto/file")));

        // A link in the target must not take the files somewhere else.
        var outside = Files.createDirectory(directory.resolve("fuori"));
        var trap = Files.createDirectory(remote.resolve("trappola"));
        Files.createSymbolicLink(trap.resolve("cartella"), outside);
        assertThrows(IOException.class, () -> extract(archive, trap));
        assertEquals(List.of(), children(outside));
        var text = file("a:b");
        var error = assertThrows(FilesException.class, () -> extract(text, remote.resolve("vuota")));
        assertFalse(error.getMessage().contains("Exiting"), error.getMessage());
    }

    @ParameterizedTest
    @EnumSource
    void searchesTouchesAndComputesChecksums(FileAccess.Protocol protocol) throws Exception {
        connect(protocol);
        for (var name : STRANGE) {
            write(name, "prima riga\nparola " + name.length() + "\n");
        }
        write("-", "parola nel trattino\n");
        Files.createDirectory(remote.resolve("cartella"));
        write("cartella/x", "una Parola\nla parola giusta\n");
        Files.write(remote.resolve("binario"), new byte[]{0, 'p', 'a', 'r', 'o', 'l', 'a', '\n'});
        Files.createSymbolicLink(remote.resolve("cartella/link"), remote.resolve("@x"));
        var names = list().stream().map(RemoteFile::name).toList();
        var known = file("@x");
        var found = shell(known, shell -> ServerCommands.search(shell, remote.toString(), names, "^.*parola"));
        assertFalse(found.truncated());
        assertTrue(found.text().contains("./cartella/x:2:la parola giusta"), found.text());
        assertTrue(found.text().contains("./-:1:parola nel trattino"), found.text());
        assertTrue(found.text().contains("./-n:2:parola 2"), found.text());
        assertFalse(found.text().contains("binario") || found.text().contains("link"), found.text());
        for (var expression : List.of("-e", "nulla di simile", "$(touch colpito)")) {
            assertEquals("", shell(known, shell ->
                    ServerCommands.search(shell, remote.toString(), names, expression)).text());
        }
        assertProblem("Espressione non valida", () -> shell(known, shell ->
                ServerCommands.search(shell, remote.toString(), names, "[")));
        Files.writeString(remote.resolve("enorme"), ("parola " + "x".repeat(1_000) + "\n").repeat(2_000));
        assertTrue(shell(known, shell ->
                ServerCommands.search(shell, remote.toString(), List.of("enorme"), "parola")).truncated());

        // echo -n ciao | sha256sum
        for (var name : List.of("riga\nnuova", "-n", "a\\b")) {
            write(name, "ciao");
            var file = file(name);
            assertEquals("b133a0c0e9bee3be20163d2ad31d6248db292aa6dcb1ee087a2aa50e0fc75ae2",
                    shell(file, shell -> ServerCommands.checksum(shell, file)));
        }

        var old = FileTime.from(Instant.ofEpochSecond(1_600_000_000));
        Files.setLastModifiedTime(remote.resolve("@x"), old);
        Files.setLastModifiedTime(remote.resolve("-n"), old);
        Files.createSymbolicLink(remote.resolve("verso"), Path.of("@x"));
        var link = file("verso");
        var dash = file("-n");
        shell(link, shell -> {
            ServerCommands.touch(shell, List.of(link, dash));
            return true;
        });
        assertEquals(old, Files.getLastModifiedTime(remote.resolve("@x")), "the link was followed");
        assertTrue(Files.getLastModifiedTime(remote.resolve("-n")).toMillis() > old.toMillis());
    }

    /** Otherwise it would go on for hours, or leave half a copy behind. */
    @ParameterizedTest
    @EnumSource
    void whatIsCancelledStopsAndLeavesNothing(FileAccess.Protocol protocol) throws Exception {
        for (var end : End.values()) {
            connect(protocol);
            write("file", "contenuto");
            var file = file("file");
            var pid = directory.resolve("pid-" + end);
            var temporary = remote.resolve(PartialFiles.newName());
            var job = new ServerJob(session.files().orElseThrow());
            var result = CompletableFuture.supplyAsync(() -> {
                try {
                    return job.withShell(file.path(), shell -> shell.run(ServerCommands.START + """
                            mkdir "$t"; echo x > "$t/file"
                            (echo $$ > "$1"; exec sleep 300)
                            echo no > "$1.continued"
                            """, List.of(temporary.toString(), remote + "/risultato", pid.toString()))).toString();
                } catch (IOException e) {
                    return e.getMessage();
                }
            });
            assertTrue(Fx.waitUntil(() -> Files.exists(pid) && !read(pid).isBlank(), 10_000), "not started");
            var script = ProcessHandle.of(Long.parseLong(read(pid).strip())).orElseThrow();
            assertTrue(Fx.waitUntil(() -> script.descendants().count() > 0, 5_000), "nothing to stop");
            var started = script.descendants().toList();
            assertTrue(Files.exists(temporary));
            if (end == End.CANCELLED) {
                job.cancel();
                assertEquals("Annullato", result.get());
            } else {
                session.close();
                result.get();
            }
            assertTrue(Fx.waitUntil(() -> !script.isAlive() && started.stream().noneMatch(ProcessHandle::isAlive),
                    5_000), end + ": still running");
            assertTrue(Fx.waitUntil(() -> !Files.exists(temporary), 5_000), end + ": not cleaned");
            assertFalse(Files.exists(Path.of(pid + ".continued")));
            session.close();
        }
    }

    @ParameterizedTest
    @EnumSource
    void commandsFollowOneAnotherAndLeaveNoProcesses(FileAccess.Protocol protocol) throws Exception {
        connect(protocol);
        write("file", "x");
        var file = file("file");
        var shells = new ArrayList<String>();
        shell(file, shell -> {
            for (int i = 0; i < 50; i++) {
                var output = shell.run("echo \"$1\"; exit $2", List.of("numero '" + i, "" + i % 5));
                assertEquals("numero '" + i, output.text());
                assertEquals(i % 5, output.status());
            }
            shells.add(shell.run("ps -o ppid= -p $PPID", List.of()).text());
            return true;
        });
        var main = ProcessHandle.of(Long.parseLong(shells.getFirst().strip()));
        assertTrue(Fx.waitUntil(() -> main.isEmpty() || !main.get().isAlive(), 5_000), "the shell is still running");
    }

    @Test
    void commandsNeverActOnOtherFilesWithTheSamePath() throws Exception {
        // This server shows its files from another folder, and has no shell.
        var server = new TestServer(TestServer.ecKey(), "segreta");
        server.serveFiles(remote);
        resources.add(server);
        server.start();
        connect(new SshHost("127.0.0.1", server.port(), "anna", AuthMethod.PASSWORD, Optional.empty()),
                FileAccess.SFTP);
        write("file", "x");
        assertProblem("Questo comando ha bisogno di una shell", () ->
                new ServerJob(session.files().orElseThrow()).<Boolean>withShell("/file", _ -> true));

        // Here the same paths are other files for the shell.
        connect(FileAccess.Protocol.SFTP);
        var real = session.files().orElseThrow();
        write("altro", "diverso");
        var mixed = new FileSource() {
            @Override
            public RemoteFiles open() throws IOException {
                var files = real.open();
                return (RemoteFiles) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[]{RemoteFiles.class}, (_, method, arguments) ->
                                method.getName().equals("find") ? files.find(remote + "/altro")
                                        : method.invoke(files, arguments));
            }

            @Override
            public ServerShell openShell() throws IOException {
                return real.openShell();
            }
        };
        assertProblem("I percorsi di SFTP non corrispondono", () ->
                new ServerJob(mixed).withShell(remote + "/file", _ -> {
                    throw new AssertionError("it must not run");
                }));
    }

    @Test
    void urlsHaveNoSecrets() throws Exception {
        connect(FileAccess.Protocol.SCP);
        var url = session.files().orElseThrow().url();
        assertTrue(url.matches("scp://[^:/]+@127\\.0\\.0\\.1:\\d+"), url);
    }

    // --- Helpers ---

    private interface Action {
        void run() throws Exception;
    }

    private static void assertProblem(String start, Action action) {
        var message = assertThrows(FilesException.class, action::run).getMessage();
        assertTrue(message.startsWith(start), message);
    }

    private <T> T shell(RemoteFile known, ServerJob.Work<ServerShell, T> work) throws IOException {
        return new ServerJob(session.files().orElseThrow()).withShell(known.path(), work);
    }

    private boolean compress(RemoteFile known, List<String> names, String target) throws IOException {
        return shell(known, shell -> {
            ServerCommands.compress(shell, remote.toString(), names, remote + "/" + target);
            return true;
        });
    }

    private boolean extract(RemoteFile archive, Path target) throws IOException {
        return shell(archive, shell -> ServerCommands.extract(shell, archive, target.toString()));
    }

    private java.util.SequencedMap<RemoteFile, String> plan(List<RemoteFile> files, String typed) throws IOException {
        try (var remoteFiles = session.files().orElseThrow().open()) {
            return Destinations.find(remoteFiles, files, remote.toString(), typed);
        }
    }

    private List<RemoteFile> list() throws IOException {
        try (var files = session.files().orElseThrow().open()) {
            return files.list(remote.toString());
        }
    }

    private RemoteFile file(String name) throws IOException {
        return list().stream().filter(file -> file.name().equals(name)).findFirst().orElseThrow();
    }

    private void write(String name, String text) throws IOException {
        Files.writeString(remote.resolve(name), text);
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            return "";
        }
    }

    private static List<Path> children(Path folder) throws IOException {
        try (var files = Files.list(folder)) {
            return files.toList();
        }
    }

    private List<Path> leftovers() {
        try (var files = Files.walk(directory)) {
            return files.filter(file -> PartialFiles.isPartialName(file.getFileName().toString())
                    && Files.exists(file, LinkOption.NOFOLLOW_LINKS)).toList();
        } catch (IOException | java.io.UncheckedIOException _) {
            return List.of(directory);
        }
    }

    private void connect(FileAccess.Protocol protocol) throws Exception {
        var server = new OpenSshServer(Files.createTempDirectory(directory, "server"));
        resources.add(server);
        connect(new SshHost("127.0.0.1", server.port(), System.getProperty("user.name"), AuthMethod.KEY,
                Optional.of(server.key())), new FileAccess(protocol, ""));
    }

    private void connect(SshHost host, FileAccess access) throws Exception {
        var environment = new SshEnvironment(new KnownHosts(directory.resolve("known_hosts"), List.of()),
                Optional.empty(), List.of());
        session = SshTerminal.configured(_ -> new SshSetup(ConnectionSpec.separate(SshRoute.direct(host)), access, ""),
                environment, "", "").open(80, 24, FakePrompts.answering("segreta"));
        resources.add(session);
    }
}
