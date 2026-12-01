package app.tessera.ui;

import app.tessera.files.FileAccess;
import app.tessera.files.LocalPrograms;
import app.tessera.files.OperationLog;
import app.tessera.files.OperationLog.Outcome;
import app.tessera.files.PartialFiles;
import app.tessera.files.Places;
import app.tessera.files.RemoteFile;
import app.tessera.files.Scratch;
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
import javafx.beans.property.SimpleStringProperty;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The actions that need a shell on the server, from their menu. */
@Timeout(90)
class FileActionsTest {

    @TempDir
    Path directory;

    private final FakeFileDialogs answers = new FakeFileDialogs();
    private final OperationLog log = new OperationLog();
    private Path remote;
    private Path local;
    private OpenSshServer server;
    private TerminalSession session;
    private Scratch scratch;
    private FilesPane pane;
    private Stage stage;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        remote = Files.createDirectory(directory.resolve("remote")).toRealPath();
        local = Files.createDirectory(directory.resolve("local")).toRealPath();
        Files.createDirectory(remote.resolve("cartella"));
        Files.writeString(remote.resolve("cartella/dentro"), "parola nascosta\n");
        Files.writeString(remote.resolve("nota.txt"), "parola\n");
        server = new OpenSshServer(Files.createDirectory(directory.resolve("server")));
        var host = new SshHost("127.0.0.1", server.port(), System.getProperty("user.name"), AuthMethod.KEY,
                Optional.of(server.key()));
        var environment = new SshEnvironment(new KnownHosts(directory.resolve("known_hosts"), List.of()),
                Optional.empty(), List.of());
        session = SshTerminal.configured(_ -> new SshSetup(ConnectionSpec.separate(SshRoute.direct(host)),
                FileAccess.SFTP, ""), environment, "", "").open(80, 24, FakePrompts.answering(""));
        scratch = new Scratch(directory.resolve("appunti"));
        var none = directory.resolve("manca").toString();
        Fx.call(() -> {
            pane = new FilesPane(session.files().orElseThrow(), new FileTools(answers, PartialFiles.inMemory(),
                    Places.inMemory(), scratch, new LocalPrograms(none, none, none)), log, "prova",
                    new SimpleStringProperty(""), _ -> false, wide -> pane.setWide(wide), () -> { });
            stage = new Stage();
            stage.setTitle("Tessera UI test");
            stage.setScene(new Themes().install(new Scene(pane, 1200, 720)));
            stage.show();
            return null;
        });
        await("not opened", () -> !pane.folder().isEmpty());
        go("files-path", remote);
        awaitNames("cartella", "nota.txt");
    }

    @AfterEach
    void close() throws Exception {
        Fx.call(() -> {
            pane.close();
            stage.close();
            return null;
        });
        session.close();
        server.close();
        scratch.close();
    }

    @Test
    void duplicatesCompressesAndExtracts() throws Exception {
        select("nota.txt");
        answers.text = Optional.of("copia.txt");
        fire("files-menu-duplicate");
        awaitNames("cartella", "copia.txt", "nota.txt");
        assertEquals(remote + "/nota (copia).txt", answers.initials.getLast());
        assertEquals(List.of("copia.txt"), selected());
        assertEquals("parola\n", Files.readString(remote.resolve("copia.txt")));

        select("cartella", "nota.txt");
        answers.text = Optional.of("tutto.tgz");
        fire("files-menu-compress");
        awaitNames("cartella", "copia.txt", "nota.txt", "tutto.tgz");
        assertEquals(remote + "/archivio.tar.gz", answers.initials.getLast());
        assertEquals(List.of("tutto.tgz"), selected());
        fire("files-menu-compress");
        await("no error", () -> message().equals("Esiste già: " + remote + "/tutto.tgz"));

        answers.text = Optional.of("estratto/");
        fire("files-menu-extract");
        awaitNames("cartella", "estratto", "copia.txt", "nota.txt", "tutto.tgz");
        assertEquals("parola nascosta\n", Files.readString(remote.resolve("estratto/cartella/dentro")));
        select("tutto.tgz");
        fire("files-menu-extract");
        await("no warning", () -> message().startsWith("Estratto, ma alcuni file esistevano già"));
        Thread.sleep(500);
        assertTrue(Fx.call(this::message).startsWith("Estratto, ma"), "the new list must not clear it");
    }

    @Test
    void searchesTouchesAndVerifies() throws Exception {
        select("cartella", "nota.txt");
        answers.text = Optional.of("parola");
        fire("files-menu-search");
        await("no result", () -> pane.lookup("#page-text") != null);
        var text = Fx.call(() -> ((TextArea) pane.lookup("#page-text")).getText());
        assertEquals(List.of("./cartella/dentro:1:parola nascosta", "./nota.txt:1:parola"),
                text.lines().sorted().toList());
        Fx.save(Fx.snapshot(pane), "files-search");
        press("page-close");
        answers.text = Optional.of("manca");
        fire("files-menu-search");
        await("no result", () -> pane.lookup("#page-text") instanceof TextArea area
                && area.getText().equals("Nessun risultato"));
        press("page-close");

        var old = FileTime.from(Instant.ofEpochSecond(1_600_000_000));
        Files.setLastModifiedTime(remote.resolve("nota.txt"), old);
        press("files-refresh");
        await("the list is old", () -> table().files().getLast().modified().equals(old.toInstant()));
        select("nota.txt");
        fire("files-menu-touch");
        await("not touched", () -> Files.getLastModifiedTime(remote.resolve("nota.txt")).compareTo(old) > 0);

        press("files-wide");
        Files.writeString(local.resolve("uguale"), "parola\n");
        Files.writeString(local.resolve("diverso"), "altro\n");
        go("local-path", local);
        await("the list is old", () -> table().files().getLast().modified().isAfter(old.toInstant()));
        for (var name : List.of("uguale", "diverso")) {
            await("no local file", () -> pane.local().table().files().stream()
                    .anyMatch(file -> file.name().equals(name)));
            Fx.call(() -> {
                pane.local().table().reveal(name);
                return null;
            });
            select("nota.txt");
            int before = answers.shown.size();
            fire("files-menu-checksum");
            await("no answer", () -> answers.shown.size() > before);
            assertTrue(answers.shown.getLast().startsWith(name.equals("uguale")
                    ? "I due file sono uguali\n" : "I due file sono diversi\n"), answers.shown.getLast());
        }
    }

    @Test
    void cancelsACommandAndAsksBeforeClosing() throws Exception {
        var big = remote.resolve("grande");
        try (var file = new java.io.RandomAccessFile(big.toFile(), "rw")) {
            // Reading it takes much longer than the test, and no space on the disk.
            file.setLength(200L * 1024 * 1024 * 1024);
        }
        press("files-refresh");
        awaitNames("cartella", "grande", "nota.txt");
        select("grande");
        answers.text = Optional.of("grande.tgz");
        fire("files-menu-compress");
        await("not started", () -> partial().isPresent());
        assertEquals(1, Fx.call(this::tasks));
        Fx.save(Fx.snapshot(pane), "files-command");
        assertTrue(Fx.call(pane::isBusy));
        assertFalse(Fx.call(pane::confirmClose));
        assertEquals("Ci sono comandi sui file in corso. Verranno interrotti.", answers.questions.getLast());

        Fx.call(() -> {
            ((Button) pane.lookup(".task-row").lookup(".button")).fire();
            return null;
        });
        assertEquals(0, Fx.call(this::tasks));
        assertFalse(Fx.call(pane::isBusy));
        assertTrue(Fx.waitUntil(() -> partial().isEmpty(), 10_000), "left behind: " + partial());
        assertFalse(Files.exists(remote.resolve("grande.tgz")));
        assertTrue(Fx.waitUntil(() -> log.entries().stream().anyMatch(entry -> entry.action().equals("Comprimi")
                && entry.outcome() == Outcome.STOPPED), 5_000), "" + log.entries());
        assertEquals("", Fx.call(this::message));

        // Closing the files stops it too.
        fire("files-menu-compress");
        await("not started", () -> partial().isPresent());
        Fx.call(() -> {
            pane.close();
            return null;
        });
        assertTrue(Fx.waitUntil(() -> partial().isEmpty(), 10_000), "left behind: " + partial());
    }

    // --- Helpers ---

    private Optional<Path> partial() {
        try (Stream<Path> files = Files.list(remote)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".part")).findFirst();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private int tasks() {
        pane.applyCss();
        return pane.lookupAll(".task-row").size();
    }

    @SuppressWarnings("unchecked")
    private FileTable<RemoteFile> table() {
        return (FileTable<RemoteFile>) pane.lookup("#files-table");
    }

    private String message() {
        return ((Label) pane.lookup("#files-message")).getText();
    }

    private List<String> selected() throws Exception {
        return Fx.call(() -> table().selected().stream().map(RemoteFile::name).toList());
    }

    private void select(String... names) throws Exception {
        Fx.call(() -> {
            table().getSelectionModel().clearSelection();
            for (var name : names) {
                table().getSelectionModel().select(table().files().stream()
                        .filter(file -> file.name().equals(name)).findFirst().map(FileTable.Entry::new).orElseThrow());
            }
            return null;
        });
    }

    private void fire(String id) throws Exception {
        Fx.call(() -> {
            find(pane.menu().getItems(), id).orElseThrow().fire();
            return null;
        });
    }

    private static Optional<MenuItem> find(List<MenuItem> items, String id) {
        return items.stream().flatMap(item -> item instanceof Menu menu ? menu.getItems().stream() : Stream.of(item))
                .filter(item -> id.equals(item.getId())).findFirst();
    }

    private void press(String id) throws Exception {
        Fx.call(() -> {
            pane.applyCss();
            ((Button) pane.lookup("#" + id)).fire();
            return null;
        });
    }

    private void go(String id, Path folder) throws Exception {
        Fx.call(() -> {
            pane.applyCss();
            var field = (TextField) pane.lookup("#" + id);
            field.setText(folder.toString());
            field.fireEvent(new javafx.event.ActionEvent());
            return null;
        });
    }

    private void awaitNames(String... names) throws Exception {
        await("not shown: " + List.of(names), () -> table() != null
                && table().files().stream().map(RemoteFile::name).toList().equals(List.of(names)));
    }

    private static void await(String problem, Callable<Boolean> condition) throws Exception {
        assertTrue(Fx.waitUntil(() -> {
            try {
                return Fx.call(condition);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, 15_000), problem);
    }
}
