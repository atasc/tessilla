package app.tessera.ui;

import app.tessera.files.Transfer.Conflict;
import app.tessera.layout.PaneId;
import app.tessera.ssh.AuthMethod;
import app.tessera.ssh.ConnectionSpec;
import app.tessera.ssh.KnownHosts;
import app.tessera.ssh.PortForward;
import app.tessera.ssh.SshEnvironment;
import app.tessera.ssh.SshHost;
import app.tessera.ssh.SshRoute;
import app.tessera.ssh.SshTerminal;
import app.tessera.terminal.Appearance;
import app.tessera.testing.FakePrompts;
import app.tessera.testing.Fx;
import app.tessera.testing.IsolatedInput;
import app.tessera.testing.TestServer;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Drives the file pane beside a real terminal, connected to a temporary server. */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class FilesPaneTest {

    /** Answers given to the pane, and the questions it asked. */
    private static final class Answers implements FileDialogs {

        private final List<String> questions = new ArrayList<>();
        private List<Path> files = List.of();
        private Optional<Path> folder = Optional.empty();
        private Optional<String> name = Optional.empty();
        private Optional<Conflict> conflict = Optional.empty();
        private boolean confirmed;

        @Override
        public List<Path> chooseFiles() {
            return files;
        }

        @Override
        public Optional<Path> chooseFolder(String title) {
            return folder;
        }

        @Override
        public Optional<String> askName(String title, String current) {
            return name;
        }

        @Override
        public boolean confirm(String question, String action) {
            questions.add(question);
            return confirmed;
        }

        @Override
        public Optional<Conflict> askConflict(String message) {
            questions.add(message);
            return conflict;
        }
    }

    @TempDir
    Path directory;

    private final Answers answers = new Answers();
    private Path remote;
    private Path local;
    private TestServer server;
    private WorkspaceView view;
    private Stage stage;
    private IsolatedInput input;
    private PaneId pane;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        remote = Files.createDirectory(directory.resolve("remote"));
        local = Files.createDirectory(directory.resolve("local"));
        Files.createDirectories(remote.resolve("documenti/vecchi"));
        Files.writeString(remote.resolve("documenti/nota.txt"), "nota");
        Files.writeString(remote.resolve("leggimi"), "ciao");
        server = new TestServer(TestServer.ecKey(), "segreta");
        server.serveFiles(remote);
        server.start();
        var host = new SshHost("127.0.0.1", server.port(), "anna", AuthMethod.PASSWORD, Optional.empty());
        var environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
        var ssh = SshTerminal.factory(_ -> ConnectionSpec.separate(SshRoute.direct(host)), environment, "prova", "");
        run(() -> {
            view = new WorkspaceView((columns, rows, _) ->
                    ssh.open(columns, rows, FakePrompts.answering("segreta")),
                    Appearance.defaults(), _ -> true, () -> { });
            view.setFileDialogs(answers);
            stage = new Stage();
            input = new IsolatedInput(stage);
            stage.setTitle("Tessera UI test");
            stage.setScene(new Themes().install(new Scene(view, 1200, 720)));
            stage.show();
            view.newTab();
        });
        pane = get(() -> view.workspace().selectedTab().orElseThrow().focused());
        await("the terminal did not connect", () -> terminal().hasFiles());
    }

    @AfterEach
    void close() throws Exception {
        run(() -> {
            view.close();
            stage.close();
        });
        assertTrue(Fx.waitUntil(() -> server.server.getActiveSessions().isEmpty(), 5_000), "connection leaked");
        server.close();
        try (var files = Files.walk(directory)) {
            assertTrue(files.noneMatch(file -> file.toString().endsWith(".part")), "partial file left behind");
        }
    }

    @Test
    void browsesAndChangesFilesOnTheSameConnection() throws Exception {
        int columns = get(() -> terminal().view().getTerminalSize().columns());
        openFiles();
        assertEquals(List.of("documenti", "leggimi"), names());
        assertEquals("/", get(() -> field("files-path").getText()));
        assertEquals(1, server.server.getActiveSessions().size());
        assertEquals(1, server.passwords.size());
        await("the terminal did not shrink", () -> terminal().view().getTerminalSize().columns() < columns);

        select("documenti");
        key(KeyCode.ENTER);
        awaitNames("vecchi", "nota.txt");
        run(() -> field("files-filter").setText("NOTA"));
        assertEquals(List.of("nota.txt"), names());
        Fx.save(Fx.snapshot(view), "files-1-filter");

        // A folder that cannot be opened leaves the current one, and its path, as they were.
        run(() -> {
            field("files-path").setText("/manca");
            field("files-path").fireEvent(new javafx.event.ActionEvent());
        });
        await("no error", () -> message().startsWith("Non esiste"));
        assertEquals("/documenti", get(() -> field("files-path").getText()));
        assertEquals(List.of("nota.txt"), names());
        run(() -> field("files-filter").clear());

        answers.name = Optional.of("../fuori");
        press("files-new-folder");
        await("no error", () -> message().contains("Nome non valido"));
        assertFalse(Files.exists(remote.resolve("fuori")));
        answers.name = Optional.of("nuovi");
        press("files-new-folder");
        awaitNames("nuovi", "vecchi", "nota.txt");

        select("nota.txt");
        answers.name = Optional.of("appunti.txt");
        key(KeyCode.F2);
        awaitNames("nuovi", "vecchi", "appunti.txt");

        select("vecchi");
        key(KeyCode.DELETE);
        assertTrue(answers.questions.getLast().contains("tutto il contenuto"));
        assertTrue(Files.exists(remote.resolve("documenti/vecchi")), "a refused question must change nothing");
        answers.confirmed = true;
        key(KeyCode.DELETE);
        awaitNames("nuovi", "appunti.txt");

        // Names changed by others appear after a refresh.
        Files.writeString(remote.resolve("documenti/zeta"), "");
        press("files-refresh");
        awaitNames("nuovi", "appunti.txt", "zeta");
        key(KeyCode.BACK_SPACE);
        awaitNames("documenti", "leggimi");
        assertEquals(1, server.passwords.size(), "there must be a single login");
    }

    @Test
    void transfersFilesAndAsksAboutExistingOnes() throws Exception {
        openFiles();
        var tree = Files.createDirectory(local.resolve("sito"));
        Files.writeString(tree.resolve("index.html"), "<p>ciao</p>");
        answers.folder = Optional.of(tree);
        press("files-upload-folder");
        awaitDetails(0, "Completato");
        awaitNames("documenti", "sito", "leggimi");
        assertEquals("<p>ciao</p>", Files.readString(remote.resolve("sito/index.html")));
        assertTrue(answers.questions.isEmpty());

        // Dropping a file that exists asks first, and giving up starts nothing.
        var readme = Files.writeString(local.resolve("leggimi"), "nuovo");
        run(() -> files().dropFiles(List.of(readme)));
        await("no question", () -> answers.questions.size() == 1);
        assertTrue(answers.questions.getFirst().contains("leggimi"));
        assertEquals(1, rows());
        answers.conflict = Optional.of(Conflict.SKIP);
        answers.files = List.of(readme);
        press("files-upload");
        awaitDetails(0, "saltati: 1");
        assertEquals("ciao", Files.readString(remote.resolve("leggimi")));

        var target = Files.createDirectory(directory.resolve("scaricati"));
        Files.writeString(target.resolve("leggimi"), "locale");
        answers.folder = Optional.of(target);
        answers.conflict = Optional.of(Conflict.REPLACE);
        run(() -> {
            var table = table();
            table.getSelectionModel().clearSelection();
            assertTrue(terminal().lookup("#files-download").isDisabled());
            table.getSelectionModel().select(0);
            table.getSelectionModel().select(2);
            assertFalse(terminal().lookup("#files-download").isDisabled());
        });
        press("files-download");
        awaitDetails(0, "file: 2");
        assertEquals("ciao", Files.readString(target.resolve("leggimi")));
        assertEquals("nota", Files.readString(target.resolve("documenti/nota.txt")));
        Fx.save(Fx.snapshot(view), "files-2-transfers");

        int before = rows();
        run(() -> button(row(0), "Togli").fire());
        assertEquals(before - 1, rows());
    }

    @Test
    void cancelsTransfersAndProtectsThemWhenClosing() throws Exception {
        openFiles();
        var huge = local.resolve("disco.img");
        try (var file = new RandomAccessFile(huge.toFile(), "rw")) {
            file.setLength(20L * 1024 * 1024 * 1024);
        }
        answers.files = List.of(huge);
        press("files-upload");
        awaitDetails(0, " di 20");
        Fx.save(Fx.snapshot(view), "files-3-running");
        run(() -> button(row(0), "Annulla").fire());
        awaitDetails(0, "Annullato");
        assertFalse(Files.exists(remote.resolve("disco.img")));

        press("files-upload");
        awaitDetails(0, " di 20");
        assertTrue(get(() -> terminal().busy()));
        press("files-close");
        assertTrue(answers.questions.getLast().contains("trasferimenti in corso"));
        assertTrue(get(() -> terminal().lookup(".files-pane") != null), "a refusal must keep the pane");
        answers.confirmed = true;
        press("files-close");
        assertTrue(get(() -> terminal().lookup(".files-pane") == null));
        assertTrue(get(() -> Focus.isInside(terminal().view())), "the terminal must get the focus back");
        await("partial file left behind", () -> {
            try (var files = Files.list(remote)) {
                return files.noneMatch(file -> file.toString().endsWith(".part"));
            }
        });
        assertEquals(1, server.server.getActiveSessions().size(), "the terminal must stay connected");

        // It can be opened again, with the shortcut too.
        run(() -> input.send(terminal().view(),
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.S, true, true, false, false)));
        awaitNames("documenti", "leggimi");
    }

    @Test
    void managesLocalAndRemoteFilesInPlaceOfTheTerminal() throws Exception {
        var size = get(() -> terminal().view().getTerminalSize());
        Files.writeString(local.resolve("piccolo.txt"), "p");
        Files.writeString(local.resolve("grande.txt"), "molto più grande");
        Files.createDirectories(local.resolve("album/foto"));
        run(() -> input.send(terminal().view(),
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.D, true, true, false, false)));
        awaitNames("documenti", "leggimi");
        // The local files start in the real home folder, so leave it before doing anything.
        run(() -> {
            field("local-path").setText(local.toString());
            field("local-path").fireEvent(new javafx.event.ActionEvent());
        });
        awaitLocal("album", "grande.txt", "piccolo.txt");
        assertTrue(get(() -> terminal().view().getScene() == null), "the files must take the place of the terminal");
        assertTrue(get(() -> Focus.isInside(table())), "the files must have the keyboard");
        assertFalse(get(() -> terminal().lookup("#files-upload").isVisible()));
        Fx.save(Fx.snapshot(view), "manager-1");

        // Sorting keeps the folders first.
        run(() -> {
            var column = localTable().getColumns().get(1);
            column.setSortType(TableColumn.SortType.DESCENDING);
            localTable().getSortOrder().setAll(List.of(column));
        });
        assertEquals(List.of("album", "grande.txt", "piccolo.txt"), localNames());
        run(() -> localTable().getColumns().get(1).setSortType(TableColumn.SortType.ASCENDING));
        assertEquals(List.of("album", "piccolo.txt", "grande.txt"), localNames());

        // Tab changes list, and F5 copies to the other one, without more questions.
        send(table(), KeyCode.TAB);
        assertTrue(get(() -> Focus.isInside(localTable())));
        run(() -> localTable().getSelectionModel().clearAndSelect(0));
        send(localTable(), KeyCode.F5);
        awaitDetails(0, "Completato");
        awaitNames("album", "documenti", "leggimi");
        assertTrue(Files.isDirectory(remote.resolve("album/foto")));
        send(localTable(), KeyCode.TAB);
        assertTrue(get(() -> Focus.isInside(table())));
        select("leggimi");
        press("files-copy");
        awaitLocal("album", "piccolo.txt", "leggimi", "grande.txt");
        assertEquals("ciao", Files.readString(local.resolve("leggimi")));
        assertTrue(answers.questions.isEmpty());
        Files.writeString(local.resolve("leggimi"), "modificato");
        press("files-copy");
        assertTrue(answers.questions.getLast().contains("leggimi"), "existing files need an answer");
        assertEquals("modificato", Files.readString(local.resolve("leggimi")));

        // A double click on a file must not copy it.
        int before = rows();
        run(() -> files().local().activate(localTable().getItems().getLast()));
        send(table(), KeyCode.ENTER);
        Thread.sleep(300);
        assertEquals(before, rows());

        changesLocalFiles();

        // The terminal comes back as it was, beside the same files.
        press("files-wide");
        assertTrue(get(() -> terminal().view().getScene() != null));
        assertTrue(get(() -> terminal().lookup("#local-table") == null));
        assertEquals(List.of("album", "documenti", "leggimi"), names());
        press("files-wide");
        awaitLocal("piccolo.txt", "leggimi", "grande.txt");
        press("files-close");
        assertTrue(get(() -> Focus.isInside(terminal().view())));
        await("the terminal has another size", () -> terminal().view().getTerminalSize().equals(size));
        assertTrue(get(() -> terminal().busy()));
        assertEquals(1, server.passwords.size());
    }

    private void changesLocalFiles() throws Exception {
        answers.name = Optional.of("../fuori");
        press("local-new-folder");
        await("no error", () -> message().contains("Nome non valido"));
        answers.name = Optional.of("nuova");
        press("local-new-folder");
        await("no folder", () -> localNamesNow().contains("nuova"));
        selectLocal("nuova");
        answers.name = Optional.of("album");
        send(localTable(), KeyCode.F2);
        await("no error", () -> message().startsWith("Esiste già"));
        answers.name = Optional.of("vecchia");
        send(localTable(), KeyCode.F2);
        await("not renamed", () -> localNamesNow().contains("vecchia"));

        // Deleting never follows a link.
        Files.createSymbolicLink(local.resolve("album/fuori"), remote);
        Files.createSymbolicLink(local.resolve("vecchia/fuori"), remote.resolve("leggimi"));
        run(() -> {
            localTable().getSelectionModel().clearSelection();
            localTable().getItems().stream().filter(file -> file.folder())
                    .forEach(localTable().getSelectionModel()::select);
        });
        answers.confirmed = false;
        send(localTable(), KeyCode.DELETE);
        assertTrue(answers.questions.getLast().contains("questo computer"));
        assertTrue(Files.exists(local.resolve("album")));
        answers.confirmed = true;
        send(localTable(), KeyCode.DELETE);
        awaitLocal("piccolo.txt", "leggimi", "grande.txt");
        assertEquals("ciao", Files.readString(remote.resolve("leggimi")));
    }

    @Test
    void opensTheFileManagerOnceConnected() throws Exception {
        var host = new SshHost("127.0.0.1", server.port(), "anna", AuthMethod.PASSWORD, Optional.empty());
        var environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
        var ssh = SshTerminal.factory(_ -> ConnectionSpec.separate(SshRoute.direct(host)), environment, "file", "");
        run(() -> view.openFiles((columns, rows, _) ->
                ssh.open(columns, rows, FakePrompts.answering("segreta"))));
        pane = get(() -> view.workspace().selectedTab().orElseThrow().focused());
        await("no local files", () -> terminal().lookup("#local-table") != null);
        awaitNames("documenti", "leggimi");
        assertTrue(get(() -> Focus.isInside(table())), "the files must have the keyboard");
    }

    @Test
    void showsPermissionsLikeLs() {
        assertEquals("rwxr-x---", FileTable.permissions(0750));
        assertEquals("---------", FileTable.permissions(0));
        assertEquals("rw-r--r--", FileTable.permissions(0644));
    }

    @SuppressWarnings("unchecked")
    private TableView<app.tessera.files.LocalFile> localTable() {
        return (TableView<app.tessera.files.LocalFile>) terminal().lookup("#local-table");
    }

    private List<String> localNames() {
        return get(this::localNamesNow);
    }

    private List<String> localNamesNow() {
        return localTable() == null ? List.of()
                : localTable().getItems().stream().map(app.tessera.files.LocalFile::name).toList();
    }

    private void awaitLocal(String... expected) throws Exception {
        assertTrue(Fx.waitUntil(() -> localNames().equals(List.of(expected)), 10_000),
                () -> "local files: " + localNames().size() + ", message: " + get(this::message));
    }

    private void selectLocal(String name) throws Exception {
        run(() -> {
            localTable().getSelectionModel().clearSelection();
            localTable().getSelectionModel().select(localTable().getItems().stream()
                    .filter(file -> file.name().equals(name)).findFirst().orElseThrow());
        });
    }

    private void send(Node target, KeyCode code) throws Exception {
        run(() -> input.send(target, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false)));
    }

    @Test
    void showsAndChangesPortsOfTheOpenConnection() throws Exception {
        int port;
        try (var probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        run(() -> view.paneMenu(pane).getItems().get(1).fire());
        press("forwards-start");
        assertTrue(portMessage().contains("porte"));
        run(() -> {
            field("forward-bind-port").setText(Integer.toString(port));
            field("forward-target-port").setText(Integer.toString(server.port()));
        });
        press("forwards-start");
        await("the port is not active", () -> portRows().size() == 1 && text(portRows().getFirst()).contains("Attiva"));
        Fx.save(Fx.snapshot(view), "forwards-1-active");
        try (var socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            socket.setSoTimeout(5_000);
            assertEquals("SSH-2.0", new String(socket.getInputStream().readNBytes(7)));
        }

        // A port for other computers needs a confirmation. Refusing it changes nothing.
        run(() -> {
            field("forward-bind-host").setText("0.0.0.0");
            field("forward-bind-port").setText("1");
            field("forward-target-port").setText("22");
        });
        press("forwards-start");
        assertTrue(answers.questions.getLast().contains("altri computer"));
        assertEquals(1, get(() -> portRows().size()));
        assertEquals("1", get(() -> field("forward-bind-port").getText()), "a refusal must keep what was typed");

        // Closing the pane leaves the port open.
        press("forwards-close");
        assertTrue(get(() -> Focus.isInside(terminal().view())));
        try (var _ = new Socket(InetAddress.getLoopbackAddress(), port)) {
            run(() -> input.send(terminal().view(),
                    new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.G, true, true, false, false)));
        }
        run(() -> button(portRows().getFirst(), "Chiudi").fire());
        await("the port is still listed", () -> portRows().isEmpty());

        // Files and ports take the same place.
        openFiles();
        assertTrue(get(() -> terminal().lookup("#forwards-start") == null));
        run(() -> terminal().toggleForwards(answers));
        assertTrue(get(() -> terminal().lookup("#files-table") == null));
        assertEquals(1, server.passwords.size());
    }

    @Test
    void portsThatCannotOpenAreReportedBesideTheTerminal() throws Exception {
        try (var busy = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            var host = new SshHost("127.0.0.1", server.port(), "anna", AuthMethod.PASSWORD, Optional.empty());
            var environment = new SshEnvironment(
                    new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
            var spec = new ConnectionSpec(SshRoute.direct(host), List.of(new PortForward(
                    PortForward.Kind.LOCAL, "", busy.getLocalPort(), "127.0.0.1", 22)), true);
            var ssh = SshTerminal.factory(_ -> spec, environment, "con porte", "");
            run(() -> view.openTab((columns, rows, _) ->
                    ssh.open(columns, rows, FakePrompts.answering("segreta"))));
            pane = get(() -> view.workspace().selectedTab().orElseThrow().focused());
            await("no warning", () -> terminal().lookup(".session-warning") != null);
            Thread.sleep(300);
            assertTrue(get(() -> text(terminal().lookup(".session-warning"))).contains("occupata"));
            assertTrue(get(() -> terminal().busy()));
            Fx.save(Fx.snapshot(view), "forwards-2-warning");
            run(() -> button(terminal().lookup(".session-warning"), "Nascondi").fire());
            assertTrue(get(() -> terminal().lookup(".session-warning") == null));
        }
    }

    private String portMessage() {
        return get(() -> ((Label) terminal().lookup("#forwards-message")).getText());
    }

    /** The rows are in a scroll pane, whose contents exist only after a layout. */
    private List<Node> portRows() {
        terminal().applyCss();
        terminal().layout();
        return List.copyOf(terminal().lookupAll(".transfer-row"));
    }

    private static String text(Node parent) {
        return parent.lookupAll(".label").stream().map(node -> ((Label) node).getText())
                .collect(java.util.stream.Collectors.joining(" "));
    }

    @Test
    void localTerminalsHaveNoRemoteFiles() throws Exception {
        var other = get(() -> new WorkspaceView((_, _, _) -> {
            throw new IOException("not connected");
        }, Appearance.defaults(), _ -> true, () -> { }));
        try {
            run(() -> {
                other.setFileDialogs(answers);
                other.newTab();
                var only = other.workspace().selectedTab().orElseThrow().focused();
                assertTrue(other.paneMenu(only).getItems().getFirst().isDisable());
                assertTrue(other.paneMenu(only).getItems().get(1).isDisable());
                other.frame(only).terminal().toggleFiles(answers);
                other.frame(only).terminal().toggleForwards(answers);
            });
            assertTrue(get(() -> other.lookup(".files-pane") == null));
        } finally {
            run(other::close);
        }
    }

    @Test
    void understandsFoldersReportedByShells() {
        assertEquals(Optional.of("/home/anna"), FilesPane.terminalPath("/home/anna"));
        assertEquals(Optional.of("/home/anna/a b"), FilesPane.terminalPath("file://server/home/anna/a%20b"));
        for (var other : new String[]{null, "", " ", "relativa", "http://server/x", "file:%%", "file://server"}) {
            assertEquals(Optional.empty(), FilesPane.terminalPath(other), other);
        }
        assertEquals("0 B", TransferRow.size(0));
        assertTrue(TransferRow.size(1536).matches("1[.,]5 KB"));
        assertTrue(TransferRow.size(5L << 40).matches("5[.,]0 TB"));
    }

    private void openFiles() throws Exception {
        run(() -> {
            var item = view.paneMenu(pane).getItems().getFirst();
            assertFalse(item.isDisable());
            item.fire();
        });
        awaitNames("documenti", "leggimi");
    }

    private TerminalPane terminal() {
        return view.frame(pane).terminal();
    }

    private FilesPane files() {
        return (FilesPane) terminal().lookup(".files-pane");
    }

    private TextField field(String id) {
        return (TextField) terminal().lookup("#" + id);
    }

    @SuppressWarnings("unchecked")
    private TableView<app.tessera.files.RemoteFile> table() {
        return (TableView<app.tessera.files.RemoteFile>) terminal().lookup("#files-table");
    }

    private String message() {
        return ((Label) terminal().lookup("#files-message")).getText();
    }

    private List<String> names() {
        return get(() -> table() == null ? List.<String>of()
                : table().getItems().stream().map(app.tessera.files.RemoteFile::name).toList());
    }

    private void awaitNames(String... expected) throws Exception {
        assertTrue(Fx.waitUntil(() -> names().equals(List.of(expected)), 10_000),
                () -> "files: " + names() + ", message: " + get(this::message));
    }

    private void select(String name) throws Exception {
        run(() -> {
            table().getSelectionModel().clearSelection();
            table().getSelectionModel().select(table().getItems().stream()
                    .filter(file -> file.name().equals(name)).findFirst().orElseThrow());
        });
    }

    private void key(KeyCode code) throws Exception {
        run(() -> input.send(table(), new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false)));
    }

    private void press(String id) throws Exception {
        run(() -> ((Button) terminal().lookup("#" + id)).fire());
    }

    private List<TransferRow> transferRows() {
        terminal().applyCss();
        terminal().layout();
        return terminal().lookupAll(".transfer-row").stream().map(TransferRow.class::cast)
                .sorted((a, b) -> Double.compare(a.getLayoutY(), b.getLayoutY())).toList();
    }

    private int rows() {
        return get(() -> transferRows().size());
    }

    private TransferRow row(int index) {
        return transferRows().get(index);
    }

    private static Button button(Node parent, String text) {
        return parent.lookupAll(".button").stream().map(Button.class::cast)
                .filter(button -> button.getText().equals(text)).findFirst().orElseThrow();
    }

    /** Waits for a text in the newest transfers, which come first. */
    private void awaitDetails(int index, String text) throws Exception {
        assertTrue(Fx.waitUntil(() -> get(() -> transferRows().size() > index && details(index).contains(text)),
                20_000), () -> "transfers: " + get(() -> transferRows().isEmpty() ? "none" : details(index)));
    }

    private String details(int index) {
        return row(index).getChildren().stream().filter(Label.class::isInstance)
                .map(node -> ((Label) node).getText()).findFirst().orElse("");
    }

    private static void await(String problem, Callable<Boolean> condition) throws Exception {
        assertTrue(Fx.waitUntil(() -> get(condition), 10_000), problem);
    }

    private static void run(Runnable action) throws Exception {
        Fx.call(() -> {
            action.run();
            return null;
        });
    }

    private static <T> T get(Callable<T> action) {
        try {
            return Fx.call(action);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
