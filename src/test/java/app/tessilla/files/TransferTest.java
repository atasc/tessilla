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
import app.tessilla.testing.SlowProxy;
import app.tessilla.testing.TestServer;
import org.apache.sshd.server.session.ServerSession;
import org.apache.sshd.sftp.SftpModuleProperties;
import org.apache.sshd.sftp.server.FileHandle;
import org.apache.sshd.sftp.server.SftpEventListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(90)
class TransferTest {

    /** The server, and for OpenSSH also the protocol. */
    private enum Kind { MINA, OPENSSH, SCP }

    @TempDir
    Path directory;

    private final List<AutoCloseable> resources = new ArrayList<>();
    private Path local;
    private Path remote;
    /** Milliseconds of the network in each direction. */
    private long delay;

    @BeforeEach
    void setUp() throws Exception {
        local = Files.createDirectory(directory.resolve("local"));
        remote = Files.createDirectory(directory.resolve("remote"));
    }

    @AfterEach
    void tearDown() throws Exception {
        for (var resource : resources.reversed()) {
            resource.close();
        }
        assertTrue(Fx.waitUntil(() -> partialFiles().isEmpty(), 5_000), () -> "left behind: " + partialFiles());
    }

    // --- Both kinds of server ---

    @ParameterizedTest
    @EnumSource
    void transfersFoldersInBothDirections(Kind kind) throws Exception {
        var session = open(kind);
        var base = kind == Kind.MINA ? "/" : remote.toString();
        var tree = Files.createDirectories(local.resolve("progetto è/sub/vuota")).getParent().getParent();
        var big = new byte[3_000_000];
        new Random(1).nextBytes(big);
        Files.write(tree.resolve("grande.bin"), big);
        Files.writeString(tree.resolve("sub/città 🚀.txt"), "ciao");
        Files.writeString(tree.resolve("vuoto"), "");
        var script = Files.writeString(tree.resolve("script.sh"), "#!/bin/sh\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-x---"));
        // Links inside a folder are never followed: this one is a loop.
        Files.createSymbolicLink(tree.resolve("sub/ciclo"), tree);

        var queue = queue(session);
        var upload = await(queue.upload(List.of(tree), base, Conflict.SKIP));
        assertEquals(State.DONE, upload.state(), upload.message());
        assertEquals(4, upload.files());
        assertEquals(1, upload.skipped());
        assertEquals(upload.total(), upload.bytes());
        var sent = remote.resolve("progetto è");
        assertArrayEquals(big, Files.readAllBytes(sent.resolve("grande.bin")));
        assertEquals("ciao", Files.readString(sent.resolve("sub/città 🚀.txt")));
        assertTrue(Files.isDirectory(sent.resolve("sub/vuota")));
        assertFalse(Files.exists(sent.resolve("sub/ciclo"), LinkOption.NOFOLLOW_LINKS));
        assertEquals("rwxr-x---", permissions(sent.resolve("script.sh")));

        Files.createSymbolicLink(sent.resolve("sub/ciclo"), Path.of(".."));
        Files.createSymbolicLink(sent.resolve("rotto"), Path.of("manca"));
        var destination = Files.createDirectory(local.resolve("scaricati"));
        try (var files = session.files().orElseThrow().open()) {
            var folder = files.find(RemoteFiles.join(base, "progetto è")).orElseThrow();
            var download = await(queue.download(List.of(folder), destination, Conflict.SKIP));
            assertEquals(State.DONE, download.state(), download.message());
            assertEquals(4, download.files());
            assertEquals(2, download.skipped());
            var received = destination.resolve("progetto è");
            assertArrayEquals(big, Files.readAllBytes(received.resolve("grande.bin")));
            assertTrue(Files.isDirectory(received.resolve("sub/vuota")));
            assertTrue(Files.isExecutable(received.resolve("script.sh")));
            assertFalse(Files.isExecutable(received.resolve("grande.bin")));

            // A second download skips everything, or replaces it if asked.
            Files.writeString(received.resolve("sub/città 🚀.txt"), "modificato qui");
            Files.setPosixFilePermissions(received.resolve("sub/città 🚀.txt"),
                    PosixFilePermissions.fromString("rw-------"));
            assertEquals(0, await(queue.download(List.of(folder), destination, Conflict.SKIP)).files());
            assertEquals("modificato qui", Files.readString(received.resolve("sub/città 🚀.txt")));
            assertEquals(4, await(queue.download(List.of(folder), destination, Conflict.REPLACE)).files());
            assertEquals("ciao", Files.readString(received.resolve("sub/città 🚀.txt")));
            assertEquals("rw-------", permissions(received.resolve("sub/città 🚀.txt")));
        }
    }

    @ParameterizedTest
    @EnumSource
    void browsesRenamesAndDeletesWithoutFollowingLinks(Kind kind) throws Exception {
        var session = open(kind);
        var base = kind == Kind.MINA ? "/" : remote.toString();
        var outside = Files.createDirectory(remote.resolve("fuori"));
        Files.writeString(outside.resolve("prezioso"), "resta");
        var folder = Files.createDirectories(remote.resolve("cartella/interna")).getParent();
        Files.writeString(folder.resolve("a.txt"), "abc");
        Files.createSymbolicLink(folder.resolve("link"), Path.of("../fuori"));
        try (var files = session.files().orElseThrow().open()) {
            assertTrue(files.home().startsWith("/"));
            var entries = files.list(RemoteFiles.join(base, "cartella"));
            assertEquals(List.of("a.txt", "interna", "link"),
                    entries.stream().map(RemoteFile::name).sorted().toList());
            var link = entries.stream().filter(RemoteFile::link).findFirst().orElseThrow();
            assertTrue(link.folder());
            var text = entries.stream().filter(RemoteFile::regular).findFirst().orElseThrow();
            assertEquals(3, text.size());

            assertThrows(FilesException.class, () -> files.rename(text, "interna"));
            assertThrows(IllegalArgumentException.class, () -> files.rename(text, "../fuori/a.txt"));
            files.rename(text, "b.txt");
            assertEquals("abc", Files.readString(folder.resolve("b.txt")));
            files.makeFolder(RemoteFiles.join(base, "cartella/nuova"));
            assertThrows(FilesException.class, () -> files.makeFolder(RemoteFiles.join(base, "cartella/nuova")));
            assertTrue(assertThrows(FilesException.class, () -> files.list(RemoteFiles.join(base, "manca")))
                    .getMessage().startsWith("Non esiste"));

            files.delete(files.find(RemoteFiles.join(base, "cartella")).orElseThrow());
            assertFalse(Files.exists(folder));
            assertEquals("resta", Files.readString(outside.resolve("prezioso")));
        }
    }

    // --- Replacing remote files ---

    @ParameterizedTest
    @EnumSource(names = "MINA", mode = EnumSource.Mode.EXCLUDE)
    void openSshReplacesFilesInOneStepAndKeepsLinksAndPermissions(Kind kind) throws Exception {
        var session = open(kind);
        var queue = queue(session);
        var real = Files.writeString(remote.resolve("reale.conf"), "vecchio");
        Files.setPosixFilePermissions(real, PosixFilePermissions.fromString("rw-r-----"));
        var link = Files.createSymbolicLink(remote.resolve("config"), Path.of("reale.conf"));
        var source = Files.writeString(local.resolve("config"), "nuovo");

        assertEquals(1, await(queue.upload(List.of(source), remote.toString(), Conflict.SKIP)).skipped());
        assertEquals("vecchio", Files.readString(real));
        var replaced = await(queue.upload(List.of(source), remote.toString(), Conflict.REPLACE));
        assertEquals(State.DONE, replaced.state(), replaced.message());
        assertTrue(Files.isSymbolicLink(link));
        assertEquals("nuovo", Files.readString(real));
        assertEquals("rw-r-----", permissions(real));

        Files.createDirectory(remote.resolve("occupato"));
        var blocked = await(queue.upload(List.of(Files.writeString(local.resolve("occupato"), "x")),
                remote.toString(), Conflict.REPLACE));
        assertEquals(State.FAILED, blocked.state());
        assertTrue(Files.isDirectory(remote.resolve("occupato")));
    }

    /** Deleting the old file first could lose both, so without an atomic replacement nothing changes. */
    @Test
    void serversThatCannotReplaceSafelyKeepTheOldFile() throws Exception {
        var server = new TestServer(TestServer.ecKey(), "segreta");
        server.serveFiles(remote);
        // An empty list would mean the default extensions, so declare only an unrelated one.
        SftpModuleProperties.OPENSSH_EXTENSIONS.set(server.server, "fsync@openssh.com=1");
        var session = connect(start(server));
        try (var files = session.files().orElseThrow().open()) {
            assertFalse(files.canReplace(), "precondition: no atomic replacement");
        }
        Files.writeString(remote.resolve("a.txt"), "vecchio");
        var result = await(queue(session).upload(
                List.of(Files.writeString(local.resolve("a.txt"), "nuovo")), "/", Conflict.REPLACE));
        assertEquals(State.FAILED, result.state());
        assertTrue(result.message().contains("modo sicuro"), result.message());
        assertEquals("vecchio", Files.readString(remote.resolve("a.txt")));
    }

    // --- Cancelling and failures ---

    @ParameterizedTest
    @EnumSource(names = "MINA", mode = EnumSource.Mode.EXCLUDE)
    void cancellingKeepsTheOldFileAndLeavesTheTerminalAlone(Kind kind) throws Exception {
        var session = open(kind);
        var queue = queue(session);
        Files.writeString(remote.resolve("disco.img"), "vecchio");
        var huge = local.resolve("disco.img");
        try (var file = new RandomAccessFile(huge.toFile(), "rw")) {
            file.setLength(20L * 1024 * 1024 * 1024);
        }
        var small = Files.writeString(local.resolve("dopo.txt"), "dopo");
        var first = queue.upload(List.of(huge), remote.toString(), Conflict.REPLACE);
        var next = queue.upload(List.of(small), remote.toString(), Conflict.SKIP);
        assertTrue(Fx.waitUntil(() -> first.progress().bytes() > 1_000_000, 20_000), "not started");
        queue.cancel(first);
        queue.cancel(first);
        assertEquals(State.CANCELLED, await(first).state());
        assertEquals("", first.progress().message());
        assertEquals("vecchio", Files.readString(remote.resolve("disco.img")));
        assertEquals(State.DONE, await(next).state(), next.progress().message());
        assertEquals("dopo", Files.readString(remote.resolve("dopo.txt")));
        assertTrue(session.busy(), "the terminal must stay connected");
        assertTrue(Fx.waitUntil(() -> !queue.isBusy(), 5_000));
    }

    @Test
    void cancelsEvenWhenTheServerDoesNotAnswer() throws Exception {
        var blocked = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var server = new TestServer(TestServer.ecKey(), "segreta");
        server.serveFiles(remote).addSftpEventListener(new SftpEventListener() {
            @Override
            public void writing(ServerSession session, String id, FileHandle handle, long offset, byte[] data,
                                int start, int length) {
                blocked.countDown();
                try {
                    resume.await();
                } catch (InterruptedException _) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        var session = connect(start(server));
        resources.add(resume::countDown);
        var source = local.resolve("grande");
        Files.write(source, new byte[8_000_000]);
        var queue = queue(session);
        var transfer = queue.upload(List.of(source), "/", Conflict.SKIP);
        assertTrue(blocked.await(10, TimeUnit.SECONDS));
        long start = System.nanoTime();
        queue.cancel(transfer);
        assertTrue(System.nanoTime() - start < 500_000_000, "cancelling must not wait for the server");
        assertEquals(State.CANCELLED, await(transfer).state());
        assertFalse(Files.exists(remote.resolve("grande")));
        assertTrue(session.busy(), "the terminal must stay connected");
        resume.countDown();
    }

    @Test
    void reportsLostConnectionsAndLocalProblems() throws Exception {
        var server = new TestServer(TestServer.ecKey(), "segreta");
        server.serveFiles(remote);
        var session = connect(start(server));
        var queue = queue(session);
        Files.writeString(remote.resolve("a.txt"), "abc");
        RemoteFile file;
        try (var files = session.files().orElseThrow().open()) {
            file = files.find("/a.txt").orElseThrow();
        }
        var readOnly = Files.createDirectory(local.resolve("bloccata"));
        Files.setPosixFilePermissions(readOnly, PosixFilePermissions.fromString("r-xr-xr-x"));
        var denied = await(queue.download(List.of(file), readOnly, Conflict.SKIP));
        Files.setPosixFilePermissions(readOnly, PosixFilePermissions.fromString("rwxr-xr-x"));
        assertEquals(State.FAILED, denied.state());
        assertTrue(denied.message().startsWith("Permesso negato"), denied.message());

        // The queue keeps working after a failure, until the connection is lost.
        assertEquals(State.DONE, await(queue.download(List.of(file), local, Conflict.SKIP)).state());
        server.close();
        var lost = await(queue.download(List.of(file), local, Conflict.REPLACE));
        assertEquals(State.FAILED, lost.state());
        assertFalse(lost.message().isBlank());
        assertEquals("abc", Files.readString(local.resolve("a.txt")));
    }

    @Test
    void closingCancelsEverything() throws Exception {
        var session = open(Kind.OPENSSH);
        var queue = queue(session);
        var huge = local.resolve("disco.img");
        try (var file = new RandomAccessFile(huge.toFile(), "rw")) {
            file.setLength(20L * 1024 * 1024 * 1024);
        }
        var first = queue.upload(List.of(huge), remote.toString(), Conflict.SKIP);
        var second = queue.upload(List.of(huge), remote.toString(), Conflict.SKIP);
        assertTrue(Fx.waitUntil(() -> first.progress().bytes() > 1_000_000, 20_000));
        queue.close();
        assertEquals(State.CANCELLED, await(first).state());
        assertEquals(State.CANCELLED, await(second).state());
    }

    // --- Names and links chosen by the server ---

    @ParameterizedTest
    @ValueSource(strings = {"", ".", "..", "../fuori", "/etc/passwd", "a/b", "a\0b"})
    void refusesNamesThatCouldLeaveTheFolder(String name) {
        assertThrows(IllegalArgumentException.class, () ->
                new RemoteFile(name, "/x", false, false, true, 0, Instant.EPOCH, 0, ""));
        assertThrows(IllegalArgumentException.class, () -> TransferQueue.child(local, name));
    }

    @Test
    void acceptsOrdinaryNamesAndShowsHiddenCharacters() throws Exception {
        for (var name : List.of("a", "...", ".bashrc", "a b", "è🚀", "a\\b", "-rf", "a\nb")) {
            assertEquals(local, TransferQueue.child(local, name).getParent(), name);
        }
        assertEquals("foto�gpj.exe", RemoteFile.visible("foto‮gpj.exe"));
        assertEquals("a�b", RemoteFile.visible("a\nb"));
    }

    @Test
    void downloadsNeverWriteThroughLocalLinks() throws Exception {
        var session = open(Kind.MINA);
        Files.createDirectories(remote.resolve("dati"));
        Files.writeString(remote.resolve("dati/file"), "dal server");
        Files.writeString(remote.resolve("singolo"), "dal server");
        var outside = Files.createDirectory(directory.resolve("fuori"));
        var precious = Files.writeString(outside.resolve("file"), "prezioso");
        Files.createSymbolicLink(local.resolve("dati"), outside);
        Files.createSymbolicLink(local.resolve("singolo"), precious);
        try (var files = session.files().orElseThrow().open()) {
            var queue = queue(session);
            var folder = await(queue.download(
                    List.of(files.find("/dati").orElseThrow()), local, Conflict.REPLACE));
            assertEquals(State.FAILED, folder.state());
            assertEquals("prezioso", Files.readString(precious));

            var single = await(queue.download(
                    List.of(files.find("/singolo").orElseThrow()), local, Conflict.REPLACE));
            assertEquals(State.DONE, single.state(), single.message());
            assertEquals("prezioso", Files.readString(precious));
            assertFalse(Files.isSymbolicLink(local.resolve("singolo")));
            assertEquals("dal server", Files.readString(local.resolve("singolo")));
        }
    }

    // --- Helpers ---

    @ParameterizedTest
    @EnumSource
    void findsExistingFilesTogether(Kind kind) throws Exception {
        var folder = Files.createDirectories(remote.resolve("l'altra $(cartella)"));
        var strange = List.of("-n", "due  spazi", "l'apice", "$(touch colpito)", "città 🚀", "*", "riga\nnuova");
        for (var name : strange) {
            Files.writeString(folder.resolve(name), "");
        }
        Files.createDirectory(folder.resolve("cartella"));
        Files.createSymbolicLink(folder.resolve("rotto"), Path.of("manca"));
        var expected = new ArrayList<>(strange);
        expected.addAll(List.of("cartella", "rotto"));
        var names = new ArrayList<String>();
        // More than one group, with the missing ones in between.
        for (int i = 0; i < 450; i++) {
            names.add("manca-" + i);
            if (i % 50 == 0) {
                names.add(expected.get(i / 50));
            }
        }
        var base = kind == Kind.MINA ? "/" : remote + "/";
        var session = open(kind);
        try (var files = session.files().orElseThrow().open()) {
            assertEquals(expected, files.findExisting(base + folder.getFileName(), names));
            assertEquals(List.of(), files.findExisting(base, List.of()));
            assertEquals(List.of(), files.findExisting(base + "manca", List.of("a", "b")));
            if (kind != Kind.MINA) {
                Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rw-------"));
                try {
                    var error = assertThrows(FilesException.class,
                            () -> files.findExisting(folder.toString(), names));
                    assertTrue(error.getMessage().startsWith("Permesso negato"), error.getMessage());
                } finally {
                    Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
                }
            }
            // The channel still works, and every answer went to its own request.
            assertEquals(List.of("cartella"), files.findExisting(base + folder.getFileName(),
                    List.of("manca", "cartella")));
            assertTrue(files.find(base + folder.getFileName()).orElseThrow().folder());
        }
        assertFalse(Files.exists(folder.resolve("colpito")));
    }

    @ParameterizedTest
    @EnumSource
    void makesEmptyFilesWithoutReplacingAnything(Kind kind) throws Exception {
        var base = kind == Kind.MINA ? "/" : remote + "/";
        var outside = Files.writeString(directory.resolve("fuori"), "non toccare");
        Files.writeString(remote.resolve("esiste"), "contenuto");
        Files.createDirectory(remote.resolve("cartella"));
        Files.createSymbolicLink(remote.resolve("link"), outside);
        Files.createSymbolicLink(remote.resolve("rotto"), Path.of("manca"));
        // Opening it would wait forever.
        assertEquals(0, new ProcessBuilder("mkfifo", remote.resolve("pipe").toString()).start().waitFor());
        try (var files = open(kind).files().orElseThrow().open()) {
            for (var name : List.of("-n", "l'apice $(touch colpito)", "città 🚀.txt")) {
                files.makeFile(base + name);
                assertEquals(0, Files.size(remote.resolve(name)));
                var found = files.find(base + name).orElseThrow();
                assertTrue(found.regular() && !found.link());
            }
            // Not private like the temporary ones. The rest depends on the settings of the server.
            var permissions = permissions(remote.resolve("città 🚀.txt"));
            assertTrue(permissions.matches("rw-r[w-]-r--"), permissions);
            for (var name : List.of("esiste", "cartella", "link", "rotto", "pipe")) {
                var error = assertThrows(FilesException.class, () -> files.makeFile(base + name));
                assertTrue(error.getMessage().startsWith("Esiste già"), name + ": " + error.getMessage());
            }
            assertThrows(FilesException.class, () -> files.makeFile(base + "manca/file"));
            // The channel still works.
            assertTrue(files.find(base + "esiste").isPresent());
        }
        assertEquals("contenuto", Files.readString(remote.resolve("esiste")));
        assertEquals("non toccare", Files.readString(outside));
        assertFalse(Files.exists(remote.resolve("manca"), LinkOption.NOFOLLOW_LINKS));
        assertFalse(Files.exists(remote.resolve("colpito")));
    }

    /** With one answer at a time, 31 files would take more than 3 seconds. */
    @ParameterizedTest
    @EnumSource
    void aDistantServerIsAskedOnlyOnce(Kind kind) throws Exception {
        delay = 50;
        var names = new ArrayList<String>();
        for (int i = 0; i < 31; i++) {
            names.add("libreria-" + i + ".jar");
            Files.writeString(remote.resolve(names.getLast()), "");
        }
        var base = kind == Kind.MINA ? "/" : remote.toString();
        try (var files = open(kind).files().orElseThrow().open()) {
            long start = System.nanoTime();
            assertTrue(files.find(RemoteFiles.join(base, names.getFirst())).isPresent());
            long one = (System.nanoTime() - start) / 1_000_000;
            assertTrue(one >= 100, "the network is not slow: " + one);
            start = System.nanoTime();
            assertEquals(names, files.findExisting(base, names));
            long all = (System.nanoTime() - start) / 1_000_000;
            System.out.println(kind + ": one file " + one + " ms, 31 files " + all + " ms");
            assertTrue(all < 1_000, "31 files took " + all + " ms, and one took " + one);
        }
    }

    private TerminalSession open(Kind kind) throws Exception {
        if (kind != Kind.MINA) {
            var server = register(new OpenSshServer(directory));
            return connect(new SshHost("127.0.0.1", reach(server.port()), System.getProperty("user.name"),
                    AuthMethod.KEY, Optional.of(server.key())), kind == Kind.SCP
                    ? new FileAccess(FileAccess.Protocol.SCP, "") : FileAccess.SFTP);
        }
        var server = new TestServer(TestServer.ecKey(), "segreta");
        server.serveFiles(remote);
        return connect(start(server));
    }

    private SshHost start(TestServer server) throws IOException {
        register(server).start();
        return new SshHost("127.0.0.1", reach(server.port()), "anna", AuthMethod.PASSWORD, Optional.empty());
    }

    private int reach(int port) throws IOException {
        return delay == 0 ? port : register(new SlowProxy(port, delay)).port();
    }

    private TerminalSession connect(SshHost host) throws Exception {
        return connect(host, FileAccess.SFTP);
    }

    private TerminalSession connect(SshHost host, FileAccess access) throws Exception {
        var environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
        return register(SshTerminal.configured(_ ->
                new SshSetup(ConnectionSpec.separate(SshRoute.direct(host)), access, ""), environment, "", "")
                .open(80, 24, FakePrompts.answering("segreta")));
    }

    private TransferQueue queue(TerminalSession session) {
        return register(new TransferQueue(session.files().orElseThrow(), PartialFiles.inMemory(), Settings.DEFAULT_TRANSFERS));
    }

    private <T extends AutoCloseable> T register(T resource) {
        resources.add(resource);
        return resource;
    }

    private static Transfer.Progress await(Transfer transfer) throws InterruptedException {
        assertTrue(Fx.waitUntil(() -> transfer.progress().finished(), 40_000), "not finished");
        return transfer.progress();
    }

    private static String permissions(Path file) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(file));
    }

    private List<Path> partialFiles() {
        try (var files = Files.walk(directory)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".part")).toList();
        } catch (IOException | java.io.UncheckedIOException _) {
            return List.of(directory);
        }
    }
}
