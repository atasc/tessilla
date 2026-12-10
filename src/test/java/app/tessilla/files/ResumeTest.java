package app.tessilla.files;

import app.tessilla.files.Transfer.Conflict;
import app.tessilla.files.Transfer.Progress;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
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

        // As after restarting Tessilla: everything is new except the list on disk.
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
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory(), Settings.DEFAULT_TRANSFERS));
        var first = tree("uno", 40);
        var second = tree("due", 40);
        var transfers = List.of(queue.upload(List.of(first), remote.toString(), Conflict.SKIP),
                queue.upload(List.of(second), remote.toString(), Conflict.SKIP));
        for (var transfer : transfers) {
            var result = done(transfer);
            assertEquals(40, result.files());
            assertEquals(result.total(), result.bytes());
        }
        assertTrue(counter.most.get() >= 2 && counter.most.get() <= Settings.DEFAULT_TRANSFERS,
                "channels: " + counter.most.get());
        assertTrue(Fx.waitUntil(() -> counter.open.get() == 0, 5_000), "channels left open");
        for (var tree : List.of(first, second)) {
            assertEquals(contents(tree), contents(remote.resolve(tree.getFileName())));
        }
    }

    @Test
    void oneChannelIsEnoughIfTheServerRefusesMore() throws Exception {
        var counter = new Channels(connect(FileAccess.Protocol.SFTP, "").files().orElseThrow(), 1);
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory(), Settings.DEFAULT_TRANSFERS));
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

    /** The files wait for each other, so this only works if they are really copied together. */
    @Test
    void copiesSixFilesTogetherAndSaysWhichOnes() throws Exception {
        var together = new CountDownLatch(Settings.DEFAULT_TRANSFERS);
        var counter = new Channels(connect(FileAccess.Protocol.SFTP, "").files().orElseThrow(), Integer.MAX_VALUE);
        var shown = new AtomicInteger();
        var transfer = new AtomicReference<Transfer>();
        var started = new CountDownLatch(1);
        counter.onCreate = _ -> {
            together.countDown();
            assertTrue(await(started) && await(together), "not copied together");
            shown.accumulateAndGet(transfer.get().progress().active().size(), Math::max);
        };
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory(), Settings.DEFAULT_TRANSFERS));
        // Few and small files, in different folders.
        transfer.set(queue.upload(List.of(tree("uno", 2), tree("due", 2), tree("tre", 2)), remote.toString(),
                Conflict.SKIP));
        started.countDown();
        assertEquals(6, done(transfer.get()).files());
        assertEquals(Settings.DEFAULT_TRANSFERS, shown.get());
        assertEquals(List.of(), transfer.get().progress().active());
        assertClean();
    }

    /** Each file is held halfway, so the numbers are certain. */
    @Test
    void saysHowMuchOfEachFileIsDone() throws Exception {
        var tree = Files.createDirectory(local.resolve("avanzamento"));
        Files.createDirectories(tree.resolve("a"));
        Files.createDirectories(tree.resolve("b"));
        // The same name, so only the number can tell them apart.
        Files.write(tree.resolve("a/uguale"), new byte[300_000]);
        Files.write(tree.resolve("b/uguale"), new byte[900_000]);
        var halfway = new CountDownLatch(2);
        var goOn = new CountDownLatch(1);
        var counter = new Channels(connect(FileAccess.Protocol.SFTP, "").files().orElseThrow(), Integer.MAX_VALUE);
        counter.wrap = output -> new java.io.FilterOutputStream(output) {
            private long written;

            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException {
                out.write(bytes, offset, length);
                written += length;
                if (written > 100_000 && written - length <= 100_000) {
                    halfway.countDown();
                    assertTrue(await(goOn));
                }
            }
        };
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory(), 2));
        var transfer = queue.upload(List.of(tree), remote.toString(), Conflict.SKIP);
        assertTrue(await(halfway));
        var progress = transfer.progress();
        assertEquals(List.of("uguale", "uguale"), progress.active().stream().map(Transfer.ActiveFile::name).toList());
        assertEquals(2, progress.active().stream().map(Transfer.ActiveFile::id).distinct().count());
        assertEquals(java.util.Set.of(300_000L, 900_000L), progress.active().stream()
                .map(Transfer.ActiveFile::total).collect(java.util.stream.Collectors.toSet()));
        for (var file : progress.active()) {
            assertTrue(file.bytes() > 0 && file.bytes() < file.total(), file.toString());
        }
        assertEquals(progress.bytes(), progress.active().stream().mapToLong(Transfer.ActiveFile::bytes).sum());
        goOn.countDown();
        assertEquals(1_200_000, done(transfer).bytes());
        assertEquals(List.of(), transfer.progress().active());
    }

    /** The pauses do not count, and neither does the time spent waiting for another transfer. */
    @Test
    void measuresOnlyTheTimeSpentCopying() throws Exception {
        var counter = new Channels(connect(FileAccess.Protocol.SFTP, "").files().orElseThrow(), Integer.MAX_VALUE);
        counter.onCreate = path -> {
            try {
                Thread.sleep(600);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        };
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory(), 1));
        var first = queue.upload(List.of(tree("prima", 3)), remote.toString(), Conflict.SKIP);
        var waiting = queue.upload(List.of(tree("seconda", 1)), remote.toString(), Conflict.SKIP);
        var never = queue.upload(List.of(tree("terza", 1)), remote.toString(), Conflict.SKIP);
        assertTrue(Fx.waitUntil(() -> first.progress().files() == 1, 5_000));
        var during = first.progress().elapsed();
        assertTrue(during.toMillis() >= 600, during.toString());
        assertEquals(java.time.Duration.ZERO, waiting.progress().elapsed(), "it is only waiting");
        queue.cancel(never);
        assertEquals(java.time.Duration.ZERO, finished(never).elapsed());

        queue.pause(first);
        var paused = finished(first).elapsed();
        assertTrue(paused.compareTo(during) >= 0);
        var second = done(waiting).elapsed();
        assertTrue(second.toMillis() >= 600 && second.toMillis() < 1_500, second.toString());
        Thread.sleep(1_500);
        assertEquals(paused, first.progress().elapsed(), "the time must stop with the transfer");

        long start = System.nanoTime();
        var resumed = queue.resume(first);
        var total = done(resumed).elapsed();
        long attempt = (System.nanoTime() - start) / 1_000_000;
        assertTrue(total.compareTo(paused.plusMillis(600)) >= 0, paused + " then " + total);
        assertTrue(total.toMillis() <= paused.toMillis() + attempt, "the pause was counted: " + total);
        assertEquals(total, resumed.progress().elapsed());
        assertEquals(paused, first.progress().elapsed());
    }

    @Test
    void theLimitChangesWhileFilesAreCopied() throws Exception {
        var counter = new Channels(connect(FileAccess.Protocol.SFTP, "").files().orElseThrow(), Integer.MAX_VALUE);
        var entered = new AtomicInteger();
        var copying = new AtomicInteger();
        var most = new AtomicInteger();
        var gate = new java.util.concurrent.Semaphore(0);
        counter.onCreate = _ -> {
            entered.incrementAndGet();
            most.accumulateAndGet(copying.incrementAndGet(), Math::max);
            gate.acquireUninterruptibly();
            copying.decrementAndGet();
        };
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory(), 1));
        var transfer = queue.upload(List.of(tree("limite", 30)), remote.toString(), Conflict.SKIP);
        assertTrue(Fx.waitUntil(() -> entered.get() == 1, 5_000));
        Thread.sleep(500);
        assertEquals(1, entered.get(), "more than the limit");

        // The new channels do not wait for the first file, which can be large, to end.
        queue.setLimit(4);
        assertTrue(Fx.waitUntil(() -> entered.get() == 4, 5_000), "the new limit was not used");
        Thread.sleep(500);
        assertEquals(4, entered.get());

        // The files that started go on, but only two are followed by others.
        queue.setLimit(2);
        assertEquals(4, copying.get());
        gate.release(4);
        assertTrue(Fx.waitUntil(() -> entered.get() == 6, 5_000), "files: " + entered.get());
        Thread.sleep(500);
        assertEquals(6, entered.get());
        assertEquals(2, copying.get());
        most.set(0);
        gate.release(100);
        assertEquals(30, done(transfer).files());
        assertTrue(most.get() <= 2, "together: " + most.get());
        assertTrue(Fx.waitUntil(() -> counter.open.get() == 0, 5_000), "channels left open");
    }

    /** A helper that leaves keeps its place until its channel is closed, which can wait for the server. */
    @Test
    void aPlaceIsFreeOnlyWhenItsChannelIsClosed() throws Exception {
        var counter = new Channels(connect(FileAccess.Protocol.SFTP, "").files().orElseThrow(), Integer.MAX_VALUE);
        var entered = new AtomicInteger();
        var gate = new java.util.concurrent.Semaphore(0);
        counter.onCreate = _ -> {
            entered.incrementAndGet();
            gate.acquireUninterruptibly();
        };
        var closing = new AtomicInteger();
        var goOn = new CountDownLatch(1);
        counter.onClose = () -> {
            closing.incrementAndGet();
            await(goOn);
        };
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory(), 3));
        var transfer = queue.upload(List.of(tree("chiusura", 30)), remote.toString(), Conflict.SKIP);
        assertTrue(Fx.waitUntil(() -> entered.get() == 3, 5_000));

        // One helper leaves, but its channel is still open.
        queue.setLimit(2);
        gate.release(3);
        assertTrue(Fx.waitUntil(() -> closing.get() == 1 && entered.get() == 5, 5_000), "files: " + entered.get());

        queue.setLimit(3);
        Thread.sleep(500);
        assertEquals(3, counter.most.get(), "a channel was opened before the other one was closed");
        assertEquals(5, entered.get());

        // The helper that is already leaving is enough, so the others go on.
        queue.setLimit(2);
        gate.release(2);
        assertTrue(Fx.waitUntil(() -> entered.get() == 7, 5_000), "files: " + entered.get());
        Thread.sleep(500);
        assertEquals(1, closing.get(), "too many helpers left");

        // Once the channel is closed, its place is used at once, without waiting for a file to end.
        queue.setLimit(3);
        goOn.countDown();
        assertTrue(Fx.waitUntil(() -> entered.get() == 8, 5_000), "the place was not used again");
        gate.release(100);
        assertEquals(30, done(transfer).files());
        assertEquals(3, counter.most.get());
        assertTrue(Fx.waitUntil(() -> counter.open.get() == 0, 5_000), "channels left open");

        // No place was lost or added. Files are held, so the number of channels is certain.
        gate.drainPermits();
        entered.set(0);
        counter.most.set(0);
        var second = queue.upload(List.of(tree("ancora", 10)), remote.toString(), Conflict.SKIP);
        assertTrue(Fx.waitUntil(() -> entered.get() == 3, 5_000), "places were lost: " + entered.get());
        Thread.sleep(500);
        assertEquals(3, counter.most.get());
        queue.setLimit(1);
        gate.release(3);
        assertTrue(Fx.waitUntil(() -> entered.get() == 4 && counter.open.get() == 1, 5_000),
                "channels: " + counter.open.get());
        gate.release(100);
        assertEquals(10, done(second).files());
        assertClean();
    }

    /** Without free channels, a new transfer waits for those of the others instead of failing. */
    @Test
    void aTransferWaitsIfTheServerHasNoMoreChannels() throws Exception {
        var counter = new Channels(connect(FileAccess.Protocol.SFTP, "").files().orElseThrow(), 1);
        var started = new CountDownLatch(1);
        var goOn = new CountDownLatch(1);
        counter.onCreate = path -> {
            if (path.contains("/prima/")) {
                started.countDown();
                assertTrue(await(goOn));
            }
        };
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory(), 3));
        var first = queue.upload(List.of(tree("prima", 1)), remote.toString(), Conflict.SKIP);
        assertTrue(await(started));
        var second = queue.upload(List.of(tree("seconda", 1)), remote.toString(), Conflict.SKIP);
        var third = queue.upload(List.of(tree("terza", 1)), remote.toString(), Conflict.SKIP);
        Thread.sleep(700);
        assertFalse(second.progress().finished(), second.progress().message());
        // It can still be stopped while it waits.
        queue.cancel(third);
        assertEquals(State.CANCELLED, finished(third).state());
        goOn.countDown();
        done(first);
        done(second);
        assertClean();

        // With no other transfer, nothing will free a channel, so the problem is shown at once.
        var full = register(new TransferQueue(() -> {
            throw new IOException("refused");
        }, PartialFiles.inMemory(), 3));
        assertEquals(State.FAILED, finished(full.upload(List.of(tree("sola", 1)), remote.toString(),
                Conflict.SKIP)).state());
    }

    /** A higher limit must not start anything in a transfer that is ending. */
    @Test
    void changingTheLimitOftenLosesNothing() throws Exception {
        var counter = new Channels(connect(FileAccess.Protocol.SFTP, "").files().orElseThrow(), Integer.MAX_VALUE);
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory(), 1));
        var changing = new java.util.concurrent.atomic.AtomicBoolean(true);
        var changer = Thread.ofVirtual().start(() -> {
            for (int i = 0; changing.get(); i++) {
                queue.setLimit(Settings.MIN_TRANSFERS + i % Settings.MAX_TRANSFERS);
                Thread.yield();
            }
        });
        try {
            for (int round = 0; round < 3; round++) {
                var trees = List.of(tree("x" + round, 25), tree("y" + round, 25));
                var transfers = trees.stream().map(tree ->
                        queue.upload(List.of(tree), remote.toString(), Conflict.SKIP)).toList();
                var cancelled = queue.upload(List.of(tree("z" + round, 25)), remote.toString(), Conflict.SKIP);
                queue.cancel(cancelled);
                for (var transfer : transfers) {
                    assertEquals(25, done(transfer).files());
                }
                finished(cancelled);
                for (var tree : trees) {
                    assertEquals(contents(tree), contents(remote.resolve(tree.getFileName())));
                }
            }
        } finally {
            changing.set(false);
            changer.join();
        }
        assertTrue(Fx.waitUntil(() -> counter.open.get() == 0, 5_000), "channels left open: " + counter.open.get());
        assertTrue(counter.most.get() <= Settings.MAX_TRANSFERS + 1, "channels: " + counter.most.get());
        // All the places were given back.
        queue.setLimit(3);
        counter.most.set(0);
        done(queue.upload(List.of(tree("fine", 30)), remote.toString(), Conflict.SKIP));
        assertTrue(counter.most.get() >= 2 && counter.most.get() <= 3, "channels: " + counter.most.get());
        assertClean();
    }

    /** The server may have no more channels to remove the incomplete files. */
    @Test
    void removesEveryIncompleteFileWithTheChannelsItAlreadyHas() throws Exception {
        var together = new CountDownLatch(Settings.DEFAULT_TRANSFERS);
        var counter = new Channels(connect(FileAccess.Protocol.SFTP, "").files().orElseThrow(),
                Settings.DEFAULT_TRANSFERS);
        var tree = tree("cambia", Settings.DEFAULT_TRANSFERS);
        counter.onCreate = _ -> {
            together.countDown();
            assertTrue(await(together), "not copied together");
            // Every file changes while it is copied, so every copy fails.
            try (var files = Files.list(tree)) {
                for (var file : files.toList()) {
                    Files.writeString(file, "x", java.nio.file.StandardOpenOption.APPEND);
                }
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory(), Settings.DEFAULT_TRANSFERS));
        var failed = queue.upload(List.of(tree), remote.toString(), Conflict.SKIP);
        assertEquals(State.FAILED, finished(failed).state());
        assertFalse(failed.progress().message().contains("temporaneo"), failed.progress().message());
        try (var files = Files.list(remote.resolve("cambia"))) {
            assertEquals(List.of(), files.toList());
        }
    }

    @Test
    void takesTheChannelsAgainWhenOtherTransfersEnd() throws Exception {
        var counter = new Channels(connect(FileAccess.Protocol.SFTP, "").files().orElseThrow(), Integer.MAX_VALUE);
        int others = Settings.DEFAULT_TRANSFERS - 1;
        var othersStarted = new CountDownLatch(others);
        var endOthers = new CountDownLatch(1);
        var firstStarted = new CountDownLatch(1);
        var goOn = new CountDownLatch(1);
        var together = new CountDownLatch(Settings.DEFAULT_TRANSFERS);
        counter.onCreate = path -> {
            if (!path.contains("/grande/")) {
                othersStarted.countDown();
                assertTrue(await(endOthers));
            } else if (goOn.getCount() > 0) {
                firstStarted.countDown();
                assertTrue(await(goOn));
            } else {
                together.countDown();
                assertTrue(await(together), "the channels were not taken again");
            }
        };
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory(), Settings.DEFAULT_TRANSFERS));
        var small = new ArrayList<Transfer>();
        for (int i = 0; i < others; i++) {
            small.add(queue.upload(List.of(Files.writeString(local.resolve("piccolo-" + i), "x")),
                    remote.toString(), Conflict.SKIP));
        }
        assertTrue(await(othersStarted));
        var big = queue.upload(List.of(tree("grande", 20)), remote.toString(), Conflict.SKIP);
        assertTrue(await(firstStarted));
        assertEquals(Settings.DEFAULT_TRANSFERS, counter.open.get());
        endOthers.countDown();
        for (var transfer : small) {
            done(transfer);
        }
        assertTrue(Fx.waitUntil(() -> counter.open.get() == 1, 5_000));
        goOn.countDown();
        assertEquals(20, done(big).files());
        assertEquals(Settings.DEFAULT_TRANSFERS, counter.most.get());
    }

    @Test
    void takesFilesInTurnAndRecordsWhatHappens() throws Exception {
        var log = new OperationLog();
        var counter = new Channels(connect(FileAccess.Protocol.SFTP, "").files().orElseThrow(), 1);
        var queue = register(new TransferQueue(counter, PartialFiles.inMemory(), Settings.DEFAULT_TRANSFERS, log));
        var trees = List.of(tree("uno", 3), tree("due", 1), tree("tre", 2));
        done(queue.upload(trees, remote.toString(), Conflict.SKIP));
        assertEquals(List.of("uno", "due", "tre", "uno", "tre", "uno"), log.entries().stream()
                .filter(entry -> entry.action().equals("Carica file"))
                .map(entry -> Path.of(entry.target().split(" → ")[1]).getParent().getFileName().toString()).toList());
        assertTrue(log.entries().stream().filter(entry -> entry.action().equals("Prepara cartella")).count() >= 3);
        assertTrue(Fx.waitUntil(() -> log.entries().stream()
                .allMatch(entry -> entry.outcome() == OperationLog.Outcome.DONE), 5_000), log.entries().toString());
        assertEquals("Caricamento", log.entries().getFirst().action());
        assertEquals("file completati: 6", log.entries().getFirst().detail());

        log.clear();
        done(queue.upload(trees, remote.toString(), Conflict.SKIP));
        assertEquals(6, log.entries().stream()
                .filter(entry -> entry.outcome() == OperationLog.Outcome.SKIPPED).count());

        log.clear();
        Files.setPosixFilePermissions(remote, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            var denied = queue.upload(List.of(Files.writeString(local.resolve("negato"), "x")), remote.toString(),
                    Conflict.SKIP);
            assertEquals(State.FAILED, finished(denied).state());
            assertTrue(Fx.waitUntil(() -> log.entries().stream().filter(entry ->
                    entry.outcome() == OperationLog.Outcome.FAILED
                            && entry.detail().startsWith("Permesso negato")).count() == 2, 5_000),
                    log.entries().toString());
        } finally {
            Files.setPosixFilePermissions(remote, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Counts the open channels, and refuses those above a limit. */
    private static final class Channels implements FileSource {

        private final FileSource source;
        private final int limit;
        private final AtomicInteger open = new AtomicInteger();
        private final AtomicInteger most = new AtomicInteger();
        /** Called with the path before a file is created. */
        private volatile Consumer<String> onCreate = _ -> { };
        /** Called before a channel is closed, while it still counts as open. */
        private volatile Runnable onClose = () -> { };
        /** Changes the streams that write files. */
        private volatile java.util.function.UnaryOperator<java.io.OutputStream> wrap = output -> output;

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
            RemoteFiles files;
            try {
                files = source.open();
            } catch (IOException e) {
                // The server can have a limit too.
                open.decrementAndGet();
                throw e;
            }
            var closed = new AtomicInteger();
            return (RemoteFiles) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{RemoteFiles.class}, (_, method, arguments) -> {
                        if (method.getName().equals("close") && closed.getAndIncrement() == 0) {
                            onClose.run();
                            open.decrementAndGet();
                        }
                        if (method.getName().equals("create")) {
                            onCreate.accept((String) arguments[0]);
                        }
                        try {
                            var result = method.invoke(files, arguments);
                            return method.getName().equals("create")
                                    ? wrap.apply((java.io.OutputStream) result) : result;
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
        return register(new TransferQueue(session.files().orElseThrow(), new PartialFiles(journal), Settings.DEFAULT_TRANSFERS));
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
