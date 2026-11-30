package app.tessera.files;

import app.tessera.files.Transfer.Conflict;
import app.tessera.files.Transfer.Progress;
import app.tessera.files.Transfer.State;
import app.tessera.ssh.AuthMethod;
import app.tessera.ssh.ConnectionSpec;
import app.tessera.ssh.KnownHosts;
import app.tessera.ssh.SshEnvironment;
import app.tessera.ssh.SshHost;
import app.tessera.ssh.SshRoute;
import app.tessera.ssh.SshSetup;
import app.tessera.ssh.SshTerminal;
import app.tessera.terminal.TerminalSession;
import app.tessera.testing.FakePrompts;
import app.tessera.testing.Fx;
import app.tessera.testing.OpenSshServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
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
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pausing, resuming, several channels and attributes, with both protocols and a real server. */
@Timeout(120)
class ResumeTest {

    private static final int BIG = 120_000_000;

    @TempDir
    Path directory;

    private final List<AutoCloseable> resources = new ArrayList<>();
    private Path local;
    private Path remote;
    private Path journal;
    private OpenSshServer server;

    @BeforeEach
    void setUp() throws Exception {
        local = Files.createDirectory(directory.resolve("local"));
        remote = Files.createDirectory(directory.resolve("remote"));
        journal = directory.resolve("state/transfers.json");
        server = register(new OpenSshServer(directory));
    }

    @AfterEach
    void tearDown() throws Exception {
        for (var resource : resources.reversed()) {
            resource.close();
        }
    }

    // --- Resuming ---

    @ParameterizedTest
    @EnumSource(FileAccess.Protocol.class)
    void uploadsContinueAlsoFromAnotherConnection(FileAccess.Protocol protocol) throws Exception {
        var file = big(local.resolve("grande.bin"), 1);
        var queue = queue(connect(protocol, ""));
        pauseHalfway(queue, queue.upload(List.of(file), remote.toString(), Conflict.SKIP));
        assertEquals(1, partials().size());
        assertFalse(Files.exists(remote.resolve("grande.bin")));
        queue.close();

        // As after restarting Tessera: everything is new except the list on disk.
        var later = queue(connect(protocol, ""));
        var result = done(later.upload(List.of(file), remote.toString(), Conflict.SKIP));
        assertTrue(result.reused() > 1_000_000, "reused: " + result.reused());
        assertEquals(BIG, result.bytes());
        assertEquals(-1, Files.mismatch(file, remote.resolve("grande.bin")));
        assertClean();
    }

    @ParameterizedTest
    @EnumSource(FileAccess.Protocol.class)
    void downloadsContinueWithTheSameTransfer(FileAccess.Protocol protocol) throws Exception {
        big(remote.resolve("grande.bin"), 2);
        Files.writeString(remote.resolve("a-piccolo"), "piccolo");
        var session = connect(protocol, "");
        var queue = queue(session);
        var transfer = queue.download(list(session), local, Conflict.SKIP);
        pauseHalfway(queue, transfer);
        assertEquals(1, partials().size());
        // Files completed by the first attempt must not be reported as already existing.
        var result = done(queue.resume(transfer));
        assertEquals(2, result.files());
        assertEquals(0, result.skipped());
        assertTrue(result.reused() > 1_000_000, "reused: " + result.reused());
        assertEquals(-1, Files.mismatch(remote.resolve("grande.bin"), local.resolve("grande.bin")));
        assertClean();
    }

    /** Two versions must never be joined, not even if size and time look the same. */
    @ParameterizedTest
    @EnumSource(FileAccess.Protocol.class)
    void startsAgainIfTheOriginalOrTheIncompleteFileChanged(FileAccess.Protocol protocol) throws Exception {
        var session = connect(protocol, "");
        var queue = queue(session);
        var upload = big(local.resolve("su.bin"), 3);
        var paused = queue.upload(List.of(upload), remote.toString(), Conflict.SKIP);
        pauseHalfway(queue, paused);
        big(upload, 4);
        Files.setLastModifiedTime(upload, FileTime.from(Instant.ofEpochSecond(1_700_000_000)));
        assertEquals(0, done(queue.resume(paused)).reused());
        assertEquals(-1, Files.mismatch(upload, remote.resolve("su.bin")));
        assertClean();

        big(remote.resolve("giu.bin"), 5);
        var download = queue.download(list(session).stream()
                .filter(file -> file.name().equals("giu.bin")).toList(), local, Conflict.SKIP);
        pauseHalfway(queue, download);
        var partial = partials().getFirst();
        try (var file = new RandomAccessFile(partial.toFile(), "rw")) {
            file.seek(file.length() - 10);
            file.write("rovinato".getBytes(UTF_8));
        }
        assertEquals(0, done(queue.resume(download)).reused());
        assertEquals(-1, Files.mismatch(remote.resolve("giu.bin"), local.resolve("giu.bin")));
        assertClean();
    }

    @ParameterizedTest
    @EnumSource(FileAccess.Protocol.class)
    void givingUpRemovesIncompleteFiles(FileAccess.Protocol protocol) throws Exception {
        var file = big(local.resolve("grande.bin"), 6);
        var queue = queue(connect(protocol, ""));
        var cancelled = queue.upload(List.of(file), remote.toString(), Conflict.SKIP);
        awaitBytes(cancelled);
        queue.cancel(cancelled);
        assertEquals(State.CANCELLED, finished(cancelled).state());
        assertFalse(cancelled.progress().canResume());
        assertThrows(IllegalArgumentException.class, () -> queue.resume(cancelled));
        assertClean();

        var paused = queue.upload(List.of(file), remote.toString(), Conflict.SKIP);
        pauseHalfway(queue, paused);
        queue.cancel(paused);
        assertEquals(State.PAUSED, paused.progress().state(), "a finished attempt cannot change");
        queue.discard(paused);
        assertClean();
    }

    /** Closing the terminal used to close the connection before the incomplete file was removed. */
    @ParameterizedTest
    @EnumSource(FileAccess.Protocol.class)
    void closingTheTerminalStillRemovesIncompleteFiles(FileAccess.Protocol protocol) throws Exception {
        var file = big(local.resolve("grande.bin"), 7);
        for (int i = 0; i < 4; i++) {
            var session = connect(protocol, "");
            var queue = queue(session);
            var transfer = queue.upload(List.of(file), remote.toString(), Conflict.SKIP);
            awaitBytes(transfer);
            queue.close();
            session.close();
            assertEquals(State.CANCELLED, finished(transfer).state());
            assertEquals("", transfer.progress().message());
            assertClean();
            assertThrows(IOException.class, () -> {
                // The connection may end a moment after the last file is removed.
                assertTrue(Fx.waitUntil(() -> {
                    try (var _ = session.files().orElseThrow().hold()) {
                        return false;
                    } catch (IOException _) {
                        return true;
                    }
                }, 5_000), "the connection is still kept open");
                session.files().orElseThrow().hold();
            });
        }
    }

    /** The remaining data must not reach the shell, which would run it: with "sudo su -", as root. */
    @ParameterizedTest
    @ValueSource(strings = {"scp", "head"})
    void dataIsNeverRunIfTheCommandThatReceivesItStops(String command) throws Exception {
        var bin = Files.createDirectory(directory.resolve("bin"));
        var mark = directory.resolve("eseguito");
        // Takes a little data, and then stops as if it had been killed.
        Files.writeString(bin.resolve(command), "#!/bin/bash\n" + (command.equals("scp")
                ? "printf '\\0'; IFS= read -r line; printf '\\0'; " : "") + "/usr/bin/head -c 10 >/dev/null\nexit 137\n");
        Files.setPosixFilePermissions(bin.resolve(command), PosixFilePermissions.fromString("rwx------"));
        var start = Files.writeString(directory.resolve("avvia"),
                "#!/bin/bash\nexport PATH='" + bin + "':\"$PATH\"\nexec /bin/bash\n");
        Files.setPosixFilePermissions(start, PosixFilePermissions.fromString("rwx------"));
        var data = ("0123456789\ntouch '" + mark + "'\n").repeat(100).getBytes(UTF_8);
        var path = remote.resolve("file").toString();
        var session = connect(FileAccess.Protocol.SCP, start.toString());
        try (var files = session.files().orElseThrow().open()) {
            if (command.equals("head")) {
                Files.writeString(remote.resolve("file"), "inizio");
            }
            assertThrows(IOException.class, () -> {
                try (var output = command.equals("scp") ? files.create(path, data.length)
                        : files.append(path, 6, data.length)) {
                    output.write(data);
                }
            });
            assertFalse(files.isOpen());
        }
        Thread.sleep(500);
        assertFalse(Files.exists(mark), "the contents of a file were run as commands");
    }

    // --- Several channels ---

    @ParameterizedTest
    @EnumSource(FileAccess.Protocol.class)
    void copiesSeveralFilesTogetherWithinTheLimit(FileAccess.Protocol protocol) throws Exception {
        var counter = new Channels(connect(protocol, "").files().orElseThrow(), Integer.MAX_VALUE);
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory()));
        var first = tree("uno", 40);
        var second = tree("due", 40);
        var transfers = List.of(queue.upload(List.of(first), remote.toString(), Conflict.SKIP),
                queue.upload(List.of(second), remote.toString(), Conflict.SKIP));
        for (var transfer : transfers) {
            var result = done(transfer);
            assertEquals(40, result.files());
            assertEquals(result.total(), result.bytes());
        }
        assertTrue(counter.most.get() >= 2 && counter.most.get() <= TransferQueue.MAX_CHANNELS,
                "channels: " + counter.most.get());
        assertTrue(Fx.waitUntil(() -> counter.open.get() == 0, 5_000), "channels left open");
        for (var tree : List.of(first, second)) {
            assertEquals(contents(tree), contents(remote.resolve(tree.getFileName())));
        }
    }

    @Test
    void oneChannelIsEnoughIfTheServerRefusesMore() throws Exception {
        var counter = new Channels(connect(FileAccess.Protocol.SFTP, "").files().orElseThrow(), 1);
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory()));
        assertEquals(40, done(queue.upload(List.of(tree("uno", 40)), remote.toString(), Conflict.SKIP)).files());
        assertEquals(1, counter.most.get());
    }

    @Test
    void aProblemStopsEveryChannelAndCanBeResumed() throws Exception {
        Assumptions.assumeFalse("root".equals(System.getProperty("user.name")), "root can read everything");
        var tree = tree("misto", 40);
        var closed = tree.resolve("file-20");
        Files.setPosixFilePermissions(closed, PosixFilePermissions.fromString("---------"));
        var queue = queue(connect(FileAccess.Protocol.SFTP, ""));
        var failed = queue.upload(List.of(tree), remote.toString(), Conflict.SKIP);
        assertEquals(State.FAILED, finished(failed).state());
        assertTrue(failed.progress().message().contains("file-20"), failed.progress().message());
        Files.setPosixFilePermissions(closed, PosixFilePermissions.fromString("rw-------"));
        var result = done(queue.resume(failed));
        assertEquals(40, result.files());
        assertEquals(0, result.skipped());
        assertEquals(contents(tree), contents(remote.resolve("misto")));
        assertClean();
    }

    /** Counts the open channels, and refuses those above a limit. */
    private static final class Channels implements FileSource {

        private final FileSource source;
        private final int limit;
        private final AtomicInteger open = new AtomicInteger();
        private final AtomicInteger most = new AtomicInteger();

        private Channels(FileSource source, int limit) {
            this.source = source;
            this.limit = limit;
        }

        @Override
        public RemoteFiles open() throws IOException {
            int now = open.incrementAndGet();
            if (now > limit) {
                open.decrementAndGet();
                throw new IOException("too many channels");
            }
            most.accumulateAndGet(now, Math::max);
            var files = source.open();
            var closed = new AtomicInteger();
            return (RemoteFiles) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{RemoteFiles.class}, (_, method, arguments) -> {
                        if (method.getName().equals("close") && closed.getAndIncrement() == 0) {
                            open.decrementAndGet();
                        }
                        try {
                            return method.invoke(files, arguments);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }
    }

    // --- Attributes ---

    @ParameterizedTest
    @EnumSource(FileAccess.Protocol.class)
    void keepsTimesAndChangesPermissionsAndGroups(FileAccess.Protocol protocol) throws Exception {
        var time = Instant.ofEpochSecond(1_600_000_000);
        var up = Files.writeString(local.resolve("su"), "su");
        Files.setLastModifiedTime(up, FileTime.from(time));
        var session = connect(protocol, "");
        var queue = queue(session);
        done(queue.upload(List.of(up), remote.toString(), Conflict.SKIP));
        assertEquals(time, Files.getLastModifiedTime(remote.resolve("su")).toInstant());
        Files.delete(up);
        done(queue.download(list(session), local, Conflict.SKIP));
        assertEquals(time, Files.getLastModifiedTime(up).toInstant());

        var folder = Files.createDirectories(remote.resolve("cartella/sotto"));
        var inside = Files.writeString(folder.resolve("dentro"), "");
        var outside = Files.writeString(directory.resolve("fuori"), "");
        Files.setPosixFilePermissions(outside, PosixFilePermissions.fromString("rw-------"));
        Files.createSymbolicLink(folder.resolve("link"), outside);
        assertEquals(0, new ProcessBuilder("chmod", "2770", folder.getParent().toString()).start().waitFor());
        try (var files = session.files().orElseThrow().open()) {
            var top = files.find(folder.getParent().toString()).orElseThrow();
            files.changePermissions(top, 0750, false);
            assertEquals(02750, (int) Files.getAttribute(folder.getParent(), "unix:mode") & 07777, "special bits");
            assertEquals("rwx", PosixFilePermissions.toString(Files.getPosixFilePermissions(folder)).substring(0, 3));

            files.changePermissions(top, 0640, true);
            assertEquals("rw-r-----", permissions(inside));
            assertEquals("rwxr-x---", permissions(folder), "folders must stay open for those who can read them");
            assertEquals("rw-------", permissions(outside), "a link was followed");
            var link = files.find(folder.resolve("link").toString()).orElseThrow();
            assertThrows(FilesException.class, () -> files.changePermissions(link, 0777, false));
            assertThrows(FilesException.class, () -> files.changeOwner(link, "", "0", false));

            assertThrows(FilesException.class, () -> files.removeFolder(top.path()));
            assertTrue(Files.exists(inside));
            assertTrue(assertThrows(FilesException.class, () ->
                    files.changeOwner(top, "utente-che-manca", "", false)).getMessage()
                    .contains(protocol == FileAccess.Protocol.SFTP ? "UID" : "non esiste"));

            var groups = new String(new ProcessBuilder("id", "-G").start().getInputStream().readAllBytes(), UTF_8)
                    .strip().split(" ");
            Assumptions.assumeTrue(groups.length > 1, "the user has only one group");
            files.changeOwner(top, "", groups[1], true);
            assertEquals(groups[1], Files.getAttribute(inside, "unix:gid").toString());
            assertEquals(groups[0], Files.getAttribute(outside, "unix:gid").toString(), "a link was followed");
        }
    }

    // --- Helpers ---

    private static String permissions(Path file) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(file));
    }

    private static Path big(Path file, int seed) throws IOException {
        var block = new byte[1_000_000];
        var random = new Random(seed);
        try (var output = Files.newOutputStream(file, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
            for (int i = 0; i < BIG / block.length; i++) {
                random.nextBytes(block);
                output.write(block);
            }
        }
        return file;
    }

    private Path tree(String name, int count) throws IOException {
        var tree = Files.createDirectory(local.resolve(name));
        for (int i = 0; i < count; i++) {
            Files.writeString(tree.resolve("file-" + i), (name + i).repeat(20_000));
        }
        return tree;
    }

    private static List<String> contents(Path tree) throws IOException {
        var texts = new ArrayList<String>();
        try (var files = Files.list(tree)) {
            for (var file : files.sorted().toList()) {
                texts.add(file.getFileName() + " " + Files.readString(file).hashCode());
            }
        }
        return texts;
    }

    private List<RemoteFile> list(TerminalSession session) throws IOException {
        try (var files = session.files().orElseThrow().open()) {
            return files.list(remote.toString());
        }
    }

    private static void awaitBytes(Transfer transfer) throws InterruptedException {
        assertTrue(Fx.waitUntil(() -> transfer.progress().bytes() > 4_000_000, 20_000),
                () -> "not started: " + transfer.progress());
    }

    private static void pauseHalfway(TransferQueue queue, Transfer transfer) throws InterruptedException {
        awaitBytes(transfer);
        queue.pause(transfer);
        assertEquals(State.PAUSED, finished(transfer).state(), transfer.progress().message());
        assertTrue(Fx.waitUntil(() -> !queue.isBusy(), 5_000));
    }

    private static Progress finished(Transfer transfer) throws InterruptedException {
        assertTrue(Fx.waitUntil(() -> transfer.progress().finished(), 60_000),
                () -> "not finished: " + transfer.progress());
        return transfer.progress();
    }

    private static Progress done(Transfer transfer) throws InterruptedException {
        var progress = finished(transfer);
        assertEquals(State.DONE, progress.state(), progress.message());
        return progress;
    }

    private List<Path> partials() throws IOException {
        try (var files = Files.walk(directory)) {
            return files.filter(file -> PartialFiles.isPartialName(file.getFileName().toString())).toList();
        }
    }

    /** Neither incomplete files nor entries about them may remain. */
    private void assertClean() throws Exception {
        assertTrue(Fx.waitUntil(() -> {
            try {
                return partials().isEmpty()
                        && (!Files.exists(journal) || Files.readString(journal).contains("\"entries\":[]"));
            } catch (IOException _) {
                return false;
            }
        }, 5_000), "something was left behind");
    }

    private TransferQueue queue(TerminalSession session) {
        return register(new TransferQueue(session.files().orElseThrow(), new PartialFiles(journal)));
    }

    private <T extends AutoCloseable> T register(T resource) {
        resources.add(resource);
        return resource;
    }

    private TerminalSession connect(FileAccess.Protocol protocol, String shell) throws Exception {
        var host = new SshHost("127.0.0.1", server.port(), System.getProperty("user.name"),
                AuthMethod.KEY, Optional.of(server.key()));
        var environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
        return register(SshTerminal.configured(_ -> new SshSetup(ConnectionSpec.separate(SshRoute.direct(host)),
                new FileAccess(protocol, shell), ""), environment, "", "")
                .open(80, 24, FakePrompts.answering("")));
    }
}
