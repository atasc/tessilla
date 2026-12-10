package app.tessilla.files;

import app.tessilla.files.FolderComparison.Difference;
import app.tessilla.files.FolderComparison.Kind;
import app.tessilla.files.Transfer.Direction;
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
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Editing files and making folders equal, with both protocols and a real server. */
@Timeout(90)
class RemoteChangesTest {

    private static final Instant OLD = Instant.ofEpochSecond(1_600_000_000);
    private static final Instant NEW = OLD.plusSeconds(3_600);

    @TempDir
    Path directory;

    private final List<AutoCloseable> resources = new ArrayList<>();
    private Path local;
    private Path remote;
    private TerminalSession session;
    private TransferQueue queue;

    @BeforeEach
    void setUp() throws Exception {
        local = Files.createDirectory(directory.resolve("local")).toRealPath();
        remote = Files.createDirectory(directory.resolve("remote")).toRealPath();
    }

    @AfterEach
    void tearDown() throws Exception {
        for (var resource : resources.reversed()) {
            resource.close();
        }
        try (var files = Files.walk(directory)) {
            assertTrue(files.noneMatch(file -> file.toString().endsWith(".part")), "temporary file left behind");
        }
    }

    // --- Editing ---

    @ParameterizedTest
    @EnumSource(FileAccess.Protocol.class)
    void editsKeepEverythingElseAndNeverLoseOtherChanges(FileAccess.Protocol protocol) throws Exception {
        connect(protocol);
        var real = Files.write(remote.resolve("vero.conf"), "﻿uno\r\ndue perché 🚀\r\n".getBytes(UTF_8));
        Files.setPosixFilePermissions(real, PosixFilePermissions.fromString("rw-r-----"));
        var link = Files.createSymbolicLink(remote.resolve("link.conf"), Path.of("vero.conf"));
        try (var files = open()) {
            var opened = RemoteText.load(files, find(files, link));
            assertEquals("uno\ndue perché 🚀\n", opened.text());
            assertEquals(real.toString(), opened.path());
            assertArrayEquals(Files.readAllBytes(real), opened.encode(opened.text()));
            var saved = opened.save(files, "tre\n", false).orElseThrow();
            assertEquals("﻿tre\r\n", Files.readString(real));
            assertTrue(Files.isSymbolicLink(link));
            assertEquals("rw-r-----", PosixFilePermissions.toString(Files.getPosixFilePermissions(real)));
            assertEquals("tre\n", saved.text());

            // The same size and time, so only the contents can reveal this change.
            var time = Files.getLastModifiedTime(real);
            Files.writeString(real, "﻿ALT\r\n");
            Files.setLastModifiedTime(real, time);
            assertEquals(Optional.empty(), saved.save(files, "quattro\n", false));
            assertEquals("﻿ALT\r\n", Files.readString(real));
            var forced = saved.save(files, "quattro\n", true).orElseThrow();
            assertEquals("﻿quattro\r\n", Files.readString(real));

            Files.delete(real);
            assertEquals(Optional.empty(), forced.save(files, "cinque\n", false));
            assertFalse(Files.exists(real));
            forced.save(files, "cinque\n", true).orElseThrow();
            assertEquals("﻿cinque\r\n", Files.readString(real));
            assertEquals("rw-r-----", PosixFilePermissions.toString(Files.getPosixFilePermissions(real)));
            assertTrue(files.isOpen());
        }
    }

    @ParameterizedTest
    @EnumSource(FileAccess.Protocol.class)
    void editsOnlyWhatCanBeSavedExactly(FileAccess.Protocol protocol) throws Exception {
        connect(protocol);
        var empty = Files.writeString(remote.resolve("vuoto"), "");
        try (var files = open()) {
            assertEquals("", RemoteText.load(files, find(files, empty)).text());
            assertThrows(FilesException.class, () ->
                    RemoteText.load(files, find(files, empty)).encode("rotto \uD800"));
            for (var bytes : List.of(new byte[]{'a', 0, 'b'}, new byte[]{(byte) 0xff}, "a\r\nb\nc".getBytes(UTF_8),
                    "a\rb".getBytes(UTF_8))) {
                var file = Files.write(remote.resolve("strano"), bytes);
                assertThrows(FilesException.class, () -> RemoteText.load(files, find(files, file)),
                        Arrays.toString(bytes));
                assertArrayEquals(bytes, Files.readAllBytes(file));
            }
            var large = Files.write(remote.resolve("grande"), new byte[RemoteText.MAX_BYTES + 1]);
            assertTrue(assertThrows(FilesException.class, () -> RemoteText.load(files, find(files, large)))
                    .getMessage().contains("2 MB"));
            assertThrows(FilesException.class, () -> RemoteText.load(files, find(files, remote)));
        }
    }

    // --- Comparing and synchronizing ---

    @ParameterizedTest
    @CsvSource({"SFTP,UPLOAD", "SFTP,DOWNLOAD", "SCP,UPLOAD", "SCP,DOWNLOAD"})
    void makesOneFolderLikeTheOther(FileAccess.Protocol protocol, Direction direction) throws Exception {
        connect(protocol);
        var source = direction == Direction.UPLOAD ? local : remote;
        var target = direction == Direction.UPLOAD ? remote : local;
        write(source, "nuovi/a/uno.txt", "uno", OLD);
        write(source, "uguale.txt", "uguale", OLD);
        write(target, "uguale.txt", "uguale", OLD.plusSeconds(1));
        write(source, "cambiato.txt", "nuovo testo", NEW);
        write(target, "cambiato.txt", "vecchio", OLD);
        write(source, "recente.txt", "dall'origine", OLD);
        write(target, "recente.txt", "più recente", NEW);
        write(source, "tipo", "un file", OLD);
        write(target, "tipo/dentro.txt", "una cartella", OLD);
        write(target, "solo/qui/extra.txt", "extra", OLD);

        var comparison = compare(direction, false);
        assertEquals("""
                cambiato.txt CHANGED
                nuovi NEW
                nuovi/a NEW
                nuovi/a/uno.txt NEW
                recente.txt TARGET_NEWER
                solo EXTRA
                solo/qui EXTRA
                solo/qui/extra.txt EXTRA
                tipo CONFLICT""", describe(comparison));
        assertEquals(1, comparison.equal());
        assertEquals("vecchio", Files.readString(target.resolve("cambiato.txt")), "comparing must change nothing");
        assertThrows(IllegalArgumentException.class, () ->
                comparison.apply(queue, choose(comparison, "tipo")));

        // Only one new file: its folders are created too, and nothing else changes.
        done(comparison.apply(queue, choose(comparison, "nuovi/a/uno.txt")));
        assertEquals("uno", Files.readString(target.resolve("nuovi/a/uno.txt")));
        assertEquals("vecchio", Files.readString(target.resolve("cambiato.txt")));
        assertTrue(Files.exists(target.resolve("solo/qui/extra.txt")));

        var rest = compare(direction, false);
        done(rest.apply(queue, rest.differences().stream()
                .filter(difference -> difference.kind() != Kind.CONFLICT).toList()));
        assertEquals("nuovo testo", Files.readString(target.resolve("cambiato.txt")));
        assertEquals("dall'origine", Files.readString(target.resolve("recente.txt")));
        assertFalse(Files.exists(target.resolve("solo")));
        assertEquals("una cartella", Files.readString(target.resolve("tipo/dentro.txt")));
        // The times were kept, so a second comparison finds nothing to do.
        assertEquals("tipo CONFLICT", describe(compare(direction, false)));
    }

    /** Between the preview and the confirmation, other people can change the files. */
    @ParameterizedTest
    @CsvSource({"SFTP,UPLOAD", "SFTP,DOWNLOAD", "SCP,UPLOAD", "SCP,DOWNLOAD"})
    void leavesOutWhatChangedAfterThePreview(FileAccess.Protocol protocol, Direction direction) throws Exception {
        connect(protocol);
        var source = direction == Direction.UPLOAD ? local : remote;
        var target = direction == Direction.UPLOAD ? remote : local;
        write(source, "cambiato", "nuovo", NEW);
        write(target, "cambiato", "vecchio", OLD);
        write(source, "nuovo", "dall'origine", NEW);
        write(target, "extra", "extra", OLD);
        write(target, "cartella/extra", "extra", OLD);
        var comparison = compare(direction, false);

        write(target, "cambiato", "di altri", NEW);
        write(target, "nuovo", "di altri", NEW);
        write(target, "extra", "di altri", NEW);
        write(target, "cartella/aggiunto", "di altri", NEW);
        var result = done(comparison.apply(queue, comparison.differences()));
        assertEquals(4, result.skipped());
        for (var name : List.of("cambiato", "nuovo", "extra", "cartella/aggiunto")) {
            assertEquals("di altri", Files.readString(target.resolve(name)), name);
        }
        assertFalse(Files.exists(target.resolve("cartella/extra")), "this one had not changed");
    }

    /** A link could lead out of the folder, and a link on one side must not delete a file on the other. */
    @ParameterizedTest
    @CsvSource({"SFTP,UPLOAD", "SFTP,DOWNLOAD", "SCP,UPLOAD", "SCP,DOWNLOAD"})
    void neverFollowsOrReplacesLinks(FileAccess.Protocol protocol, Direction direction) throws Exception {
        connect(protocol);
        var source = direction == Direction.UPLOAD ? local : remote;
        var target = direction == Direction.UPLOAD ? remote : local;
        var outside = Files.createDirectory(directory.resolve("fuori"));
        write(outside, "prezioso", "prezioso", OLD);
        Files.createSymbolicLink(source.resolve("collegata"), outside);
        write(target, "collegata/extra", "resta", OLD);
        Files.createDirectory(target.resolve("extra"));
        Files.createSymbolicLink(target.resolve("extra/link"), outside);
        write(target, "extra/file", "extra", OLD);
        write(source, "cartella/nuovo", "nuovo", OLD);
        Files.createDirectory(target.resolve("cartella"));
        write(target, "altra/extra", "extra", OLD);

        var comparison = compare(direction, false);
        assertEquals(2, comparison.ignored());
        assertEquals("""
                altra EXTRA
                altra/extra EXTRA
                cartella/nuovo NEW
                extra/file EXTRA""", describe(comparison), "a folder with a link cannot be deleted");
        done(comparison.apply(queue, choose(comparison, "extra/file")));
        assertTrue(Files.isSymbolicLink(target.resolve("extra/link")));
        assertEquals("resta", Files.readString(target.resolve("collegata/extra")));

        // A folder that becomes a link after the preview stops everything.
        Files.delete(target.resolve("cartella"));
        Files.createSymbolicLink(target.resolve("cartella"), outside);
        Files.delete(target.resolve("altra/extra"));
        Files.delete(target.resolve("altra"));
        write(outside, "extra", "extra", OLD);
        Files.createSymbolicLink(target.resolve("altra"), outside);
        for (var path : List.of("cartella/nuovo", "altra/extra")) {
            var transfer = comparison.apply(queue, choose(comparison, path));
            assertEquals(State.FAILED, finished(transfer).state(), path);
            assertTrue(transfer.progress().message().contains("cambiata"), transfer.progress().message());
        }
        try (var files = Files.list(outside)) {
            assertEquals(List.of("extra", "prezioso"),
                    files.map(file -> file.getFileName().toString()).sorted().toList());
        }
    }

    @ParameterizedTest
    @EnumSource(FileAccess.Protocol.class)
    void failsInsteadOfTreatingUnreadableFoldersAsEmpty(FileAccess.Protocol protocol) throws Exception {
        Assumptions.assumeFalse("root".equals(System.getProperty("user.name")), "root can read everything");
        connect(protocol);
        for (var side : List.of(local, remote)) {
            write(side, "chiusa/file", "testo", OLD);
            Files.setPosixFilePermissions(side.resolve("chiusa"), PosixFilePermissions.fromString("---------"));
            try {
                for (var direction : Direction.values()) {
                    assertThrows(FilesException.class, () -> compare(direction, false));
                }
            } finally {
                Files.setPosixFilePermissions(side.resolve("chiusa"), PosixFilePermissions.fromString("rwx------"));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(FileAccess.Protocol.class)
    void deletesNothingIfACopyFails(FileAccess.Protocol protocol) throws Exception {
        Assumptions.assumeFalse("root".equals(System.getProperty("user.name")), "root can read everything");
        connect(protocol);
        write(local, "illeggibile", "testo", OLD);
        write(remote, "extra", "extra", OLD);
        var comparison = compare(Direction.UPLOAD, false);
        Files.setPosixFilePermissions(local.resolve("illeggibile"), PosixFilePermissions.fromString("---------"));
        var transfer = comparison.apply(queue, comparison.differences());
        assertEquals(State.FAILED, finished(transfer).state());
        assertTrue(Files.exists(remote.resolve("extra")));
    }

    @ParameterizedTest
    @EnumSource(FileAccess.Protocol.class)
    void canCompareOnlySizes(FileAccess.Protocol protocol) throws Exception {
        connect(protocol);
        write(local, "stessa", "abc", OLD);
        write(remote, "stessa", "xyz", NEW);
        assertEquals("stessa TARGET_NEWER", describe(compare(Direction.UPLOAD, false)));
        assertEquals("stessa CHANGED", describe(compare(Direction.DOWNLOAD, false)));
        assertEquals("", describe(compare(Direction.UPLOAD, true)));
    }

    // --- Helpers ---

    private static void write(Path folder, String path, String text, Instant time) throws IOException {
        var file = folder.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        Files.setLastModifiedTime(file, FileTime.from(time));
    }

    private FolderComparison compare(Direction direction, boolean sizeOnly) throws IOException {
        try (var files = open()) {
            return FolderComparison.compare(files, local, remote.toString(), direction, sizeOnly);
        }
    }

    private static String describe(FolderComparison comparison) {
        return comparison.differences().stream().map(difference -> difference.path() + " " + difference.kind())
                .collect(Collectors.joining("\n"));
    }

    private static List<Difference> choose(FolderComparison comparison, String path) {
        return comparison.differences().stream().filter(difference -> difference.path().equals(path)).toList();
    }

    private static Progress finished(Transfer transfer) throws InterruptedException {
        assertTrue(Fx.waitUntil(() -> transfer.progress().finished(), 30_000), "not finished");
        return transfer.progress();
    }

    private static Progress done(Transfer transfer) throws InterruptedException {
        var progress = finished(transfer);
        assertEquals(State.DONE, progress.state(), progress.message());
        return progress;
    }

    private static RemoteFile find(RemoteFiles files, Path path) throws IOException {
        return files.find(path.toString()).orElseThrow();
    }

    private RemoteFiles open() throws IOException {
        return session.files().orElseThrow().open();
    }

    private <T extends AutoCloseable> T register(T resource) {
        resources.add(resource);
        return resource;
    }

    private void connect(FileAccess.Protocol protocol) throws Exception {
        var server = register(new OpenSshServer(directory));
        var host = new SshHost("127.0.0.1", server.port(), System.getProperty("user.name"),
                AuthMethod.KEY, Optional.of(server.key()));
        var environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
        session = register(SshTerminal.configured(_ -> new SshSetup(
                        ConnectionSpec.separate(SshRoute.direct(host)), new FileAccess(protocol, ""), ""),
                environment, "", "").open(80, 24, FakePrompts.answering("")));
        queue = register(new TransferQueue(session.files().orElseThrow(), PartialFiles.inMemory(), Settings.DEFAULT_TRANSFERS));
    }
}
