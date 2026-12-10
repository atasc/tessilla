package app.tessilla.ui;

import app.tessilla.files.Transfer.Conflict;
import app.tessilla.files.WebSite;
import app.tessilla.layout.PaneId;
import app.tessilla.settings.Theme;
import app.tessilla.ssh.AuthMethod;
import app.tessilla.ssh.ConnectionSpec;
import app.tessilla.ssh.KnownHosts;
import app.tessilla.ssh.PortForward;
import app.tessilla.ssh.SshEnvironment;
import app.tessilla.ssh.SshHost;
import app.tessilla.ssh.SshRoute;
import app.tessilla.ssh.SshTerminal;
import app.tessilla.terminal.Appearance;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.terminal.UserPrompts;
import app.tessilla.testing.FakePrompts;
import app.tessilla.testing.Fx;
import app.tessilla.testing.IsolatedInput;
import app.tessilla.testing.Menus;
import app.tessilla.testing.TestServer;
import javafx.scene.Parent;
import javafx.scene.control.DialogPane;
import javafx.scene.control.ButtonType;
import javafx.scene.control.TableRow;
import java.nio.file.attribute.PosixFilePermissions;
import app.tessilla.files.OperationLog;
import app.tessilla.files.BatchRename;
import app.tessilla.files.LocalPrograms;
import app.tessilla.settings.EditorSettings;
import app.tessilla.settings.EditorSettings.Editor;
import app.tessilla.files.Places.Favorites;
import app.tessilla.files.Scratch;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
import javafx.stage.Window;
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
import java.util.OptionalInt;
import java.util.concurrent.Callable;

import static app.tessilla.testing.Fx.await;
import static app.tessilla.testing.Fx.get;
import static app.tessilla.testing.Fx.run;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Drives the file pane beside a real terminal, connected to a temporary server. */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class FilesPaneTest {

    @TempDir
    Path directory;

    private final FakeFileDialogs answers = new FakeFileDialogs();
    private Scratch scratch;
    private FileTools tools;
    private Path remote;
    private Path local;
    private TestServer server;
    private WorkspaceView view;
    private final Themes themes = new Themes();
    private Stage stage;
    private IsolatedInput input;
    private PaneId pane;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    private final List<List<String>> launched = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile String launchProblem;
    private int configured;

    @BeforeEach
    void open() throws Exception {
        remote = Files.createDirectory(directory.resolve("remote"));
        local = Files.createDirectory(directory.resolve("local"));
        scratch = new Scratch(directory.resolve("appunti"));
        // Never the real printers.
        tools = new FileTools(answers, app.tessilla.files.PartialFiles.inMemory(),
                app.tessilla.files.Places.inMemory(), scratch, new LocalPrograms("diff",
                directory.resolve("lp").toString(), directory.resolve("lpstat").toString()), command -> {
                    // Never a real program.
                    if (launchProblem != null) {
                        throw new IOException(launchProblem);
                    }
                    launched.add(command);
                }, () -> configured++);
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
            view = new WorkspaceView(new TerminalSession.Factory() {
                @Override
                public TerminalSession open(int columns, int rows, UserPrompts prompts) throws Exception {
                    return ssh.open(columns, rows, FakePrompts.answering("segreta"));
                }

                @Override
                public boolean reconnects() {
                    return true;
                }
            }, Appearance.defaults(), _ -> true, () -> { });
            view.setFileTools(tools);
            stage = new Stage();
            input = new IsolatedInput(stage);
            stage.setTitle("Tessilla UI test");
            stage.setScene(themes.install(new Scene(view, 1200, 720)));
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
        assertTrue(Fx.waitUntil(() -> server.server.getActiveSessions().isEmpty(), 15_000), "connection leaked");
        server.close();
        scratch.close();
        try (var files = Files.walk(directory)) {
            assertTrue(files.noneMatch(file -> file.toString().endsWith(".part")), "partial file left behind");
        }
    }

    /** With the window of the application, and not only with the answers of the tests. */
    @Test
    void showsANewFolderEvenWithAFilter() throws Exception {
        for (int i = 0; i < 60; i++) {
            Files.createDirectory(remote.resolve("documenti/cartella-" + i));
        }
        openFiles();
        select("documenti");
        key(KeyCode.ENTER);
        assertTrue(Fx.waitUntil(() -> names().size() == 62, 10_000), "not opened");
        run(() -> field("files-filter").setText("cartella"));
        answers.real = new WindowFileDialogs(() -> stage, themes);
        run(() -> {
            Platform.runLater(() -> {
                var dialog = javafx.stage.Window.getWindows().stream().map(window -> window.getScene().getRoot())
                        .filter(DialogPane.class::isInstance).map(DialogPane.class::cast).findFirst().orElseThrow();
                ((TextField) dialog.lookup(".text-field")).setText("testupload");
                ((Button) dialog.lookupButton(ButtonType.OK)).fire();
            });
            ((Button) terminal().lookup("#files-new-folder")).fire();
        });
        assertTrue(Fx.waitUntil(() -> names().contains("testupload"), 10_000), "the new folder is hidden");
        assertTrue(Files.isDirectory(remote.resolve("documenti/testupload")));
        assertEquals("", get(() -> field("files-filter").getText()));
        assertEquals(List.of("testupload"), get(() -> table().selected().stream()
                .map(app.tessilla.files.RemoteFile::name).toList()));
        await("it is not in sight", () -> {
            terminal().applyCss();
            terminal().layout();
            return table().lookupAll(".table-row-cell").stream().map(TableRow.class::cast)
                    .anyMatch(row -> row.isVisible() && row.getItem() instanceof FileTable.Entry<?> entry
                            && entry.file() instanceof app.tessilla.files.RemoteFile file
                            && file.name().equals("testupload"));
        });

        // A filter that does not hide the folder stays.
        answers.real = null;
        run(() -> field("files-filter").setText("test"));
        answers.name = Optional.of("test-2");
        press("files-new-folder");
        awaitNames("test-2", "testupload");
        assertEquals("test", get(() -> field("files-filter").getText()));
    }

    @Test
    void makesFilesOnBothSides() throws Exception {
        openManager();
        run(() -> field("files-filter").setText("leggimi"));
        awaitNames("leggimi");
        answers.name = Optional.of("appunti.txt");
        press("files-new-file");
        // The filter would hide it.
        awaitNames("documenti", "appunti.txt", "leggimi");
        assertEquals("", Files.readString(remote.resolve("appunti.txt")));
        assertEquals(List.of("appunti.txt"), get(() -> table().selected().stream()
                .map(app.tessilla.files.RemoteFile::name).toList()));
        Fx.save(Fx.snapshot(view), "files-new-file");

        answers.name = Optional.of("leggimi");
        shiftF4(table());
        await("no error", () -> message().equals("File non creato. Esiste già: /leggimi"));
        assertEquals("ciao", Files.readString(remote.resolve("leggimi")));
        answers.name = Optional.of("../fuori");
        shiftF4(table());
        await("no error", () -> message().startsWith("File non creato. Nome non valido"));
        assertFalse(Files.exists(directory.resolve("fuori")));

        answers.name = Optional.of("da-menu.txt");
        run(() -> files().menu().getItems().stream()
                .filter(item -> "files-menu-new-file".equals(item.getId())).findFirst().orElseThrow().fire());
        awaitNames("documenti", "appunti.txt", "da-menu.txt", "leggimi");

        // On this computer.
        answers.name = Optional.of("locale.txt");
        press("local-new-file");
        await("no local file", () -> localNamesNow().contains("locale.txt"));
        assertEquals("", Files.readString(local.resolve("locale.txt")));
        assertEquals(List.of("locale.txt"), get(() -> localTable().selected().stream()
                .map(app.tessilla.files.LocalFile::name).toList()));
        Files.writeString(local.resolve("locale.txt"), "contenuto");
        shiftF4(localTable());
        await("no error", () -> message().startsWith("File non creato. Esiste già"));
        assertEquals("contenuto", Files.readString(local.resolve("locale.txt")));
        assertFalse(Files.exists(remote.resolve("locale.txt")));
    }

    private void shiftF4(Node target) throws Exception {
        run(() -> input.send(target,
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F4, true, false, false, false)));
    }

    @Test
    void movesAndRenamesSeveralFiles() throws Exception {
        Files.writeString(remote.resolve("foto-1.jpg"), "1");
        Files.writeString(remote.resolve("foto-2.jpg"), "2");
        openFiles("documenti", "foto-1.jpg", "foto-2.jpg", "leggimi");
        run(() -> table().getSelectionModel().selectRange(1, 3));
        answers.rename = Optional.of(new BatchRename("foto-(\\d)", "$1-mare", true, false));
        fireMenu("files-menu-rename-all");
        awaitNames("documenti", "1-mare.jpg", "2-mare.jpg", "leggimi");
        assertEquals(List.of("foto-1.jpg", "foto-2.jpg"), answers.renamed);

        run(() -> {
            table().getSelectionModel().clearSelection();
            table().getSelectionModel().selectRange(1, 3);
        });
        answers.text = Optional.of("documenti");
        send(table(), KeyCode.F6, true, false, false);
        awaitNames("documenti", "leggimi");
        assertEquals("/", answers.initials.getLast());
        assertEquals("2", Files.readString(remote.resolve("documenti/2-mare.jpg")));
        select("leggimi");
        answers.text = Optional.of("documenti/nota.txt");
        send(table(), KeyCode.F6, true, false, false);
        assertTrue(Fx.waitUntil(() -> get(this::message).equals("Esiste già: /documenti/nota.txt"), 15_000),
                () -> "message: " + get(this::message));
        assertEquals("/leggimi", answers.initials.getLast());
        assertEquals("nota", Files.readString(remote.resolve("documenti/nota.txt")));
        assertEquals(0, get(() -> terminal().lookupAll(".task-row").size()));

        // This server has no shell.
        answers.text = Optional.of("copia");
        send(table(), KeyCode.F5, true, false, false);
        assertTrue(Fx.waitUntil(() -> get(this::message).startsWith("Questo comando ha bisogno di una shell"),
                20_000), () -> "message: " + get(this::message));
        assertEquals("/leggimi (copia)", answers.initials.getLast());

        // F8 also deletes, after the question.
        send(table(), KeyCode.F8, false, false, false);
        assertTrue(answers.questions.getLast().contains("Eliminare"));
        assertTrue(Files.exists(remote.resolve("leggimi")));
    }

    @Test
    void copiesFilesForOtherProgramsAndPastesThem() throws Exception {
        openFiles();
        run(() -> table().getSelectionModel().selectAll());
        send(table(), KeyCode.C, false, true, false);
        awaitDetails(0, "ora puoi incollare");
        var clipboard = javafx.scene.input.Clipboard.getSystemClipboard();
        var copied = get(clipboard::getFiles).stream().map(java.io.File::toPath).toList();
        assertEquals(List.of("documenti", "leggimi"),
                copied.stream().map(path -> path.getFileName().toString()).toList());
        assertEquals("ciao", Files.readString(copied.getLast()));
        assertEquals("nota", Files.readString(copied.getFirst().resolve("nota.txt")));
        assertEquals("rwx------", permissions(copied.getFirst().getParent()));
        var text = get(() -> new String(((java.nio.ByteBuffer) clipboard.getContent(
                javafx.scene.input.DataFormat.lookupMimeType("x-special/gnome-copied-files"))).array()));
        assertEquals("copy\n" + copied.getFirst().toUri().toASCIIString().replaceFirst("/$", "") + "\n"
                + copied.getLast().toUri(), text);

        select("documenti");
        key(KeyCode.ENTER);
        awaitNames("vecchi", "nota.txt");
        send(table(), KeyCode.V, false, true, false);
        awaitNames("documenti", "vecchi", "leggimi", "nota.txt");
        assertEquals("ciao", Files.readString(remote.resolve("documenti/leggimi")));
        assertEquals("nota", Files.readString(remote.resolve("documenti/documenti/nota.txt")));

        scratch.close();
        assertFalse(Files.exists(copied.getLast()), "it must not stay on this computer");
    }

    @Test
    void usesTheNamesOfFilesElsewhere() throws Exception {
        Files.writeString(remote.resolve("l'altro file"), "");
        openFiles("documenti", "l'altro file", "leggimi");
        var clipboard = javafx.scene.input.Clipboard.getSystemClipboard();
        run(() -> {
            table().requestFocus();
            table().getSelectionModel().selectAll();
        });
        // The shortcut of the workspace that copies from the terminal comes first.
        send(table(), KeyCode.C, true, true, false);
        assertEquals("documenti\nl'altro file\nleggimi", get(clipboard::getString));
        send(table(), KeyCode.C, false, true, true);
        assertEquals("/documenti\n/l'altro file\n/leggimi", get(clipboard::getString));
        fireMenu("files-menu-urls");
        var start = "sftp://anna@127.0.0.1:" + server.port();
        assertEquals("URL dei file\n" + start + "/documenti/\n" + start + "/l%27altro%20file\n" + start + "/leggimi",
                answers.shown.getLast());

        answers.site = Optional.of(WebSite.parse("/", "https://esempio.it/a/"));
        fireMenu("files-menu-http");
        assertEquals("URL HTTP\nhttps://esempio.it/a/documenti/\nhttps://esempio.it/a/l%27altro%20file\n"
                + "https://esempio.it/a/leggimi", answers.shown.getLast());
        await("not remembered", () -> {
            fireMenuNow("files-menu-http");
            return answers.lastSite.equals(answers.site);
        });
        answers.site = Optional.of(WebSite.parse("/var/www", "http://esempio.it"));
        fireMenu("files-menu-http");
        assertEquals("Non è nella cartella del sito: /documenti", get(this::message));

        // The names reach the terminal quoted, and nothing runs until the user presses Enter.
        press("files-wide");
        assertTrue(get(() -> files().isWide()));
        select("l'altro file");
        send(table(), KeyCode.ENTER, false, true, false);
        assertFalse(get(() -> files().isWide()), "the terminal must be visible");
        Thread.sleep(300);
        assertFalse(get(this::terminalText).contains("echo:"));
        run(() -> terminal().view().sendText("\r"));
        await("not received", () -> terminalText().contains("echo:'/l'\\''altro file'"));

        // A name must never be able to press Enter.
        Files.writeString(remote.resolve("a\nrm -rf x"), "");
        press("files-refresh");
        assertTrue(Fx.waitUntil(() -> names().size() == 4, 10_000));
        select("a\nrm -rf x");
        send(table(), KeyCode.ENTER, false, true, false);
        assertTrue(get(this::message).startsWith("Il nome contiene caratteri di controllo"), get(this::message));
        run(() -> table().requestFocus());
        send(table(), KeyCode.C, true, true, false);
        assertTrue(get(this::message).startsWith("Il nome contiene caratteri di controllo"), get(this::message));
        assertFalse(get(this::terminalText).contains("rm -rf"));
    }

    @Test
    void printsOnlyAfterChoosingThePrinter() throws Exception {
        openFiles();
        select("leggimi");
        fireMenu("files-menu-print");
        await("no error", () -> message().contains("manca il programma"));
        var printed = directory.resolve("stampato");
        script("lpstat", "case $1 in -e) echo Ufficio; echo Casa;; -d) echo 'system default destination: Casa';; esac");
        script("lp", "echo \"$@\" > '" + printed + "'; cat >> '" + printed + "'");
        fireMenu("files-menu-print");
        await("no question", () -> answers.printers != null);
        assertEquals(new LocalPrograms.Printers(List.of("Ufficio", "Casa"), "Casa"), answers.printers);
        Thread.sleep(300);
        assertFalse(Files.exists(printed), "it must not print without an answer");
        answers.printer = Optional.of("Ufficio");
        fireMenu("files-menu-print");
        await("not printed", () -> !answers.shown.isEmpty());
        assertEquals("-d Ufficio -t leggimi -\nciao", Files.readString(printed));

        script("lp", "echo 'lp: coda chiusa' >&2; exit 1");
        fireMenu("files-menu-print");
        await("no error", () -> message().contains("coda chiusa"));
        assertEquals(1, answers.shown.size());
        // A folder cannot be printed.
        select("documenti");
        run(() -> showMenu(menu -> assertTrue(find(menu.getItems(), "files-menu-print").isDisable())));
    }

    private void script(String name, String text) throws Exception {
        var file = Files.writeString(directory.resolve(name), "#!/bin/sh\n" + text + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    }

    @Test
    void comparesARemoteFileWithALocalOne() throws Exception {
        Files.writeString(remote.resolve("leggimi"), "uno\ndue\n");
        openManager();
        Files.writeString(local.resolve("altro.txt"), "uno\ntre\n");
        press("local-refresh");
        await("no file", () -> localNamesNow().contains("altro.txt"));
        select("leggimi");
        send(table(), KeyCode.C, true, true, true);
        assertTrue(get(this::message).contains("seleziona un file sul server e uno su questo computer"));
        run(() -> showMenu(menu -> {
            assertTrue(find(menu.getItems(), "files-menu-compare").isDisable());
            assertTrue(find(menu.getItems(), "files-menu-checksum").isDisable());
            assertFalse(find(menu.getItems(), "files-menu-duplicate").isDisable());
        }));
        selectLocal("altro.txt");
        run(() -> showMenu(menu -> assertFalse(find(menu.getItems(), "files-menu-compare").isDisable())));
        send(table(), KeyCode.C, true, true, true);
        await("no result", () -> terminal().lookup("#page-text") != null);
        var text = get(() -> ((TextArea) terminal().lookup("#page-text")).getText());
        assertTrue(text.contains("\n-due\n+tre"), text);
        assertTrue(text.contains("--- /leggimi (server)"), text);
        Fx.save(Fx.snapshot(view), "files-compare");
        press("page-close");
        assertTrue(get(() -> files().showsLists()));

        Files.writeString(local.resolve("altro.txt"), "uno\ndue\n");
        send(table(), KeyCode.C, true, true, true);
        await("no result", () -> terminal().lookup("#page-text") != null);
        assertEquals("I due file sono uguali",
                get(() -> ((TextArea) terminal().lookup("#page-text")).getText()));
        run(() -> input.send(terminal().lookup("#page-text"),
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE, false, false, false, false)));
        assertTrue(get(() -> files().showsLists()));
    }

    /** With the windows of the application, in both themes. */
    @Test
    void theWindowsOfTheActionsWork() throws Exception {
        var real = new WindowFileDialogs(() -> stage, themes);
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> themes.set(theme));
            var typed = inDialog("text-" + theme, () -> real.askText("Duplica sul server", "Cartella o percorso.",
                    "/opt/nota.txt"), dialog -> {
                var field = (TextField) dialog.lookup(".text-field");
                assertEquals("nota.txt", field.getSelectedText());
                field.setText("  ");
                assertTrue(acceptButton(dialog).isDisabled());
                field.setText(" /opt/copia ");
                acceptButton(dialog).fire();
            });
            assertEquals(Optional.of("/opt/copia"), typed);

            var names = List.of("foto-1.jpg", "foto-2.jpg", "altro");
            var rule = inDialog("rename-" + theme, () -> real.askRenames(names, names), dialog -> {
                var status = (Label) dialog.lookup("#rename-status");
                assertTrue(acceptButton(dialog).isDisabled(), "nothing changes yet");
                ((TextField) dialog.lookup("#rename-find")).setText("foto-.*");
                ((TextField) dialog.lookup("#rename-replacement")).setText("mare");
                var regex = (javafx.scene.control.CheckBox) dialog.lookup("#rename-regex");
                regex.setSelected(true);
                assertEquals("Nomi da correggere: 2", status.getText());
                assertTrue(acceptButton(dialog).isDisabled());
                ((TextField) dialog.lookup("#rename-find")).setText("foto(");
                assertEquals("L'espressione non è valida", status.getText());
                assertTrue(acceptButton(dialog).isDisabled());
                ((TextField) dialog.lookup("#rename-find")).setText("foto");
                assertEquals("File da rinominare: 2", status.getText());
                dialog.applyCss();
                dialog.layout();
                Fx.save(dialog.snapshot(null, null), "dialog-rename-ready-" + theme);
                var list = dialog.lookup("#rename-preview");
                assertTrue(list.getBoundsInParent().getMaxY() <= status.getBoundsInParent().getMinY(),
                        "the list covers the text below");
                acceptButton(dialog).fire();
            });
            assertEquals(Optional.of(new BatchRename("foto", "mare", true, false)), rule);

            var site = inDialog("site-" + theme, () -> real.askWebSite(Optional.empty()), dialog -> {
                acceptButton(dialog).fire();
                assertTrue(dialog.getScene().getWindow().isShowing(), "https:// alone is not an address");
                dialog.lookupAll(".text-field").stream().map(TextField.class::cast)
                        .filter(field -> field.getText().equals("https://")).findFirst().orElseThrow()
                        .setText("https://esempio.it");
                acceptButton(dialog).fire();
            });
            assertEquals(Optional.of(new WebSite("/var/www/html", "https://esempio.it")), site);

            var printer = inDialog("print-" + theme, () -> real.askPrinter("Stampare nota.txt?",
                    new LocalPrograms.Printers(List.of("Ufficio", "Casa"), "")), dialog -> {
                assertTrue(acceptButton(dialog).isDisabled(), "no printer was chosen");
                assertFalse(acceptButton(dialog).isDefaultButton(), "Enter must not print");
                ((Button) dialog.lookupButton(dialog.getButtonTypes().getLast())).fire();
            });
            assertEquals(Optional.empty(), printer);

            inDialog("urls-" + theme, () -> {
                real.showText("URL dei file", "sftp://anna@esempio.it/a%20b");
                return true;
            }, dialog -> {
                acceptButton(dialog).fire();
                assertTrue(dialog.getScene().getWindow().isShowing(), "copying must not close it");
                assertEquals("sftp://anna@esempio.it/a%20b",
                        javafx.scene.input.Clipboard.getSystemClipboard().getString());
                ((Button) dialog.lookupButton(dialog.getButtonTypes().getLast())).fire();
            });
        }
    }

    private interface DialogUse {
        void accept(DialogPane dialog) throws Exception;
    }

    /** Opens a window that waits for the user, and uses it. It is closed even after a failure. */
    private static <T> T inDialog(String picture, Callable<T> open, DialogUse use) throws Exception {
        var problem = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        var result = Fx.call(() -> {
            // Once it has its final size.
            var pause = new javafx.animation.PauseTransition(javafx.util.Duration.millis(300));
            pause.setOnFinished(_ -> Platform.runLater(() -> {
                var window = javafx.stage.Window.getWindows().stream()
                        .filter(shown -> shown.getScene().getRoot() instanceof DialogPane).findFirst().orElseThrow();
                var dialog = (DialogPane) window.getScene().getRoot();
                try {
                    dialog.applyCss();
                    dialog.layout();
                    Fx.save(dialog.snapshot(null, null), "dialog-" + picture);
                    use.accept(dialog);
                } catch (Throwable e) {
                    problem.set(e);
                }
                if (window.isShowing()) {
                    window.hide();
                }
            }));
            pause.play();
            return open.call();
        });
        if (problem.get() != null) {
            throw new AssertionError(picture, problem.get());
        }
        return result;
    }

    private static Button acceptButton(DialogPane dialog) {
        return (Button) dialog.lookupButton(dialog.getButtonTypes().getFirst());
    }

    @Test
    void theMenuAndItsSubmenusAreReadable() throws Exception {
        openFiles();
        select("leggimi");
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> {
                themes.set(theme);
                view.applyCss();
                view.layout();
            });
            Menus.assertReadable(
                    () -> Menus.request(input, table()), theme, "files-menu");
        }
    }

    /**
     * Also in the list that opened it, which JavaFX ignores. The click must still reach the list: a
     * right click on another file has to select it before its menu opens.
     */
    @Test
    void aClickElsewhereClosesTheMenuAndItsSubmenu() throws Exception {
        openFiles();
        press("files-wide");
        await("no local files", () -> terminal().lookup("#local-table") != null);
        select("leggimi");
        for (var id : List.of("files-table", "files-filter", "local-table", "files-path")) {
            for (var button : List.of(MouseButton.PRIMARY, MouseButton.SECONDARY)) {
                run(() -> {
                    Menus.request(input, table());
                    var menu = files().menu();
                    var commands = (javafx.scene.control.Menu) find(menu.getItems(), "files-menu-commands");
                    Menus.openSubmenu(commands);
                    var node = terminal().lookup("#" + id);
                    var received = new java.util.concurrent.atomic.AtomicBoolean();
                    javafx.event.EventHandler<MouseEvent> handler = _ -> received.set(true);
                    node.addEventFilter(MouseEvent.MOUSE_PRESSED, handler);
                    var scene = node.localToScene(5, 5);
                    var screen = node.localToScreen(5, 5);
                    input.send(node, new MouseEvent(MouseEvent.MOUSE_PRESSED, scene.getX(), scene.getY(),
                            screen.getX(), screen.getY(), button, 1, false, false, false, false,
                            button == MouseButton.PRIMARY, false, button == MouseButton.SECONDARY,
                            false, button == MouseButton.SECONDARY, true, null));
                    node.removeEventFilter(MouseEvent.MOUSE_PRESSED, handler);
                    assertFalse(menu.isShowing(), id + " " + button);
                    assertEquals(List.of(), Menus.open().toList(), id + " " + button);
                    assertTrue(received.get(), id + " " + button);
                });
            }
        }
    }

    /** Also when they are disabled, when JavaFX shows no tooltip: only their icons say what they do. */
    @Test
    void theButtonsOfBothListsAreIconsWithTooltips() throws Exception {
        openFiles();
        var narrow = List.of("files-download", "files-here", "files-new-folder", "files-new-file",
                "files-upload", "files-upload-folder", "files-wide", "files-log");
        run(() -> narrow.forEach(this::assertIcon));
        assertEquals("Due pannelli", get(() -> button("files-wide").getAccessibleText()));
        press("files-wide");
        await("no local files", () -> terminal().lookup("#local-table") != null);
        var both = List.of("files-copy", "files-here", "files-new-folder", "files-new-file", "files-sync",
                "files-sync-browse", "files-wide", "files-log", "local-upload", "local-new-folder", "local-new-file",
                "local-rename", "local-delete");
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> {
                themes.set(theme);
                view.applyCss();
                view.layout();
                both.forEach(this::assertIcon);
            });
            Fx.save(Fx.snapshot(view), "files-buttons-" + theme);
        }
        assertEquals("Mostra il terminale", get(() -> button("files-wide").getAccessibleText()));
    }

    private Button button(String id) {
        return (Button) terminal().lookup("#" + id);
    }

    /** Whether a tooltip starts waiting when the mouse moves on a node. */
    private boolean showsTooltip(Node node, javafx.scene.control.Tooltip tooltip) {
        input.send(node, mouse(MouseEvent.MOUSE_MOVED));
        boolean waiting = tooltip.isActivated();
        input.send(node, mouse(MouseEvent.MOUSE_EXITED));
        return waiting;
    }

    private static MouseEvent mouse(javafx.event.EventType<MouseEvent> type) {
        return new MouseEvent(type, 3, 3, 3, 3, MouseButton.NONE, 0,
                false, false, false, false, false, false, false, false, false, true, null);
    }

    private void assertIcon(String id) {
        var button = (javafx.scene.control.ButtonBase) terminal().lookup("#" + id);
        assertTrue(button.isVisible() && button.getParent().isVisible() && button.getParent().isManaged(), id);
        assertEquals("", button.getText(), id);
        assertTrue(button.getGraphic() != null, id);
        assertFalse(button.getAccessibleText().isEmpty(), id);
        assertEquals(button.getAccessibleText(), button.getTooltip().getText(), id);
        // Otherwise, its slot would not receive the mouse and could not show the tooltip.
        assertEquals(button.isDisabled(), button.isMouseTransparent(), id);
        var slot = (IconSlot) button.getParent();
        assertTrue(slot.isPickOnBounds() && !slot.isDisabled() && !slot.isMouseTransparent(), id);
        assertTrue(button.isDisabled() || showsTooltip(button, button.getTooltip()), id);
        assertTrue(!button.isDisabled() || showsTooltip(slot, button.getTooltip()), id);
    }

    /** The menu only shows its keys: elsewhere in the window they must do nothing. */
    @Test
    void theKeysOfTheMenuOnlyWorkInTheList() throws Exception {
        openFiles();
        select("leggimi");
        run(() -> {
            Menus.request(input, table());
            assertTrue(files().menu().isShowing(), "a right click must open it");
            files().menu().hide();
            assertEquals(java.util.Map.of(), stage.getScene().getAccelerators());
        });
        answers.text = Optional.of("documenti/");
        for (var target : List.of(terminal().view(), field("files-filter"))) {
            run(() -> target.requestFocus());
            send(target, KeyCode.F6, true, false, false);
            send(target, KeyCode.C, false, true, false);
            send(target, KeyCode.F8, false, false, false);
        }
        assertEquals(List.of(), answers.initials);
        assertEquals(List.of(), answers.questions);
        assertEquals(0, rows());
    }

    private void send(Node target, KeyCode code, boolean shift, boolean control, boolean alt) throws Exception {
        run(() -> input.send(target, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, shift, control, alt, false)));
    }

    private void fireMenu(String id) throws Exception {
        run(() -> fireMenuNow(id));
    }

    private void fireMenuNow(String id) {
        find(files().menu().getItems(), id).fire();
    }

    /** Opens the menu, which decides what can be used. */
    private void showMenu(java.util.function.Consumer<javafx.scene.control.ContextMenu> check) {
        Menus.request(input, table());
        var menu = files().menu();
        try {
            check.accept(menu);
        } finally {
            menu.hide();
        }
    }

    private static javafx.scene.control.MenuItem find(List<javafx.scene.control.MenuItem> items, String id) {
        for (var item : items) {
            if (id.equals(item.getId())) {
                return item;
            }
            if (item instanceof javafx.scene.control.Menu menu) {
                var found = menu.getItems().stream().filter(inside -> id.equals(inside.getId())).findFirst();
                if (found.isPresent()) {
                    return found.get();
                }
            }
        }
        throw new AssertionError("No item " + id);
    }

    /** Everything shown by the terminal. */
    private String terminalText() {
        terminal().view().selectAll();
        terminal().view().copySelection();
        var text = javafx.scene.input.Clipboard.getSystemClipboard().getString();
        return text == null ? "" : text;
    }

    @Test
    void saysClearlyThatAFolderWasNotCreated() throws Exception {
        openFiles();
        press("files-wide");
        assertFalse(get(() -> terminal().lookup("#files-message").isVisible()));
        Files.setPosixFilePermissions(remote, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            answers.name = Optional.of("testupload");
            press("files-new-folder");
            await("no error", () -> message().equals("Cartella non creata. Permesso negato: /testupload"));
            // The folder is shown again after the failure, which must not remove the message.
            Thread.sleep(500);
            assertEquals("Cartella non creata. Permesso negato: /testupload", get(this::message));
            for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
                run(() -> {
                    themes.set(theme);
                    view.applyCss();
                    view.layout();
                });
                var label = get(() -> (Label) terminal().lookup("#files-message"));
                assertTrue(get(label::isVisible));
                assertTrue(get(() -> label.localToScene(label.getBoundsInLocal()).getMaxY()
                        <= table().localToScene(table().getBoundsInLocal()).getMinY()), "it must be above the files");
                Fx.save(Fx.snapshot(view), "files-problem-" + theme);
            }
        } finally {
            Files.setPosixFilePermissions(remote, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        press("files-new-folder");
        awaitNames("documenti", "testupload", "leggimi");
        assertFalse(get(() -> terminal().lookup("#files-message").isVisible()));
    }

    @Test
    void showsTheOperationsAndHowTheyEnded() throws Exception {
        openFiles();
        press("files-wide");
        var pane = get(() -> terminal().lookup(".operation-log"));
        assertFalse(get(pane::isVisible));
        press("files-log");
        assertTrue(get(pane::isVisible));
        Files.setPosixFilePermissions(remote, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            answers.name = Optional.of("testupload");
            press("files-new-folder");
            await("no failure", () -> log().stream().anyMatch(entry -> entry.action().equals("Crea cartella")
                    && entry.target().equals("/testupload") && entry.outcome() == OperationLog.Outcome.FAILED
                    && entry.detail().equals("Permesso negato: /testupload")));
        } finally {
            Files.setPosixFilePermissions(remote, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        var tree = Files.createDirectory(local.resolve("cartella"));
        for (int i = 0; i < 4; i++) {
            Files.writeString(tree.resolve("file-" + i), "contenuto riservato");
        }
        run(() -> files().dropFiles(List.of(tree)));
        awaitNames("cartella", "documenti", "leggimi");
        await("the files are not in the log", () -> log().stream()
                .filter(entry -> entry.action().equals("Carica file")
                        && entry.outcome() == OperationLog.Outcome.DONE).count() == 4
                && log().stream().noneMatch(entry -> entry.outcome() == OperationLog.Outcome.RUNNING));
        assertTrue(get(() -> log().stream().noneMatch(entry -> entry.toString().contains("riservato"))));
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> {
                themes.set(theme);
                view.applyCss();
                view.layout();
            });
            Fx.save(Fx.snapshot(view), "files-log-" + theme);
        }

        press("log-copy");
        var copied = get(() -> javafx.scene.input.Clipboard.getSystemClipboard().getString());
        assertTrue(copied.contains("Crea cartella\t/testupload\t"), copied);
        assertTrue(copied.contains("\tNon riuscita: Permesso negato: /testupload"), copied);
        assertTrue(copied.indexOf("Crea cartella") < copied.indexOf("Carica file"), "the first one must come first");
        run(() -> ((CheckBox) terminal().lookup("#log-problems")).fire());
        assertEquals(1, get(() -> log().size()));
        run(() -> {
            view.applyCss();
            view.layout();
        });
        Fx.save(Fx.snapshot(view), "files-log-problems");

        // The operations are still there after closing the files.
        run(() -> terminal().toggleFiles(tools));
        openFiles("cartella", "documenti", "leggimi");
        press("files-log");
        assertTrue(get(() -> log().stream().anyMatch(entry -> entry.target().equals("/testupload"))));
        press("log-clear");
        assertEquals(0, get(() -> log().size()));
        press("log-close");
        assertFalse(get(() -> terminal().lookup(".operation-log").isVisible()));
    }

    @SuppressWarnings("unchecked")
    private List<OperationLog.Entry> log() {
        return ((TableView<OperationLog.Entry>) terminal().lookup("#log-table")).getItems();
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
        assertEquals("", get(this::message));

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
    void goesBackAndForwardAmongTheOpenedFolders() throws Exception {
        openFiles();
        assertTrue(get(() -> button("files-back").isDisabled()));
        assertTrue(get(() -> button("files-forward").isDisabled()));
        select("documenti");
        key(KeyCode.ENTER);
        awaitNames("vecchi", "nota.txt");
        press("files-back");
        awaitNames("documenti", "leggimi");
        assertTrue(get(() -> button("files-back").isDisabled()));
        assertFalse(get(() -> button("files-forward").isDisabled()));

        // The side buttons of the mouse do the same.
        run(() -> input.send(table(), sideButton(MouseButton.FORWARD)));
        awaitNames("vecchi", "nota.txt");
        assertEquals("/documenti", get(() -> field("files-path").getText()));
        run(() -> input.send(table(), sideButton(MouseButton.BACK)));
        awaitNames("documenti", "leggimi");

        // A folder that cannot be opened is not remembered.
        run(() -> {
            field("files-path").setText("/manca");
            field("files-path").fireEvent(new javafx.event.ActionEvent());
        });
        await("no error", () -> message().startsWith("Non esiste"));
        assertTrue(get(() -> button("files-back").isDisabled()));

        // Opening another folder forgets the ones ahead.
        run(() -> {
            field("files-path").setText("/documenti/vecchi");
            field("files-path").fireEvent(new javafx.event.ActionEvent());
        });
        await("not opened", () -> button("files-forward").isDisabled());
        assertEquals("/documenti/vecchi", get(() -> files().folder()));
        run(() -> input.send(table(), altBackSpace(false)));
        awaitNames("documenti", "leggimi");
        run(() -> input.send(table(), altBackSpace(true)));
        await("not opened", () -> field("files-path").getText().equals("/documenti/vecchi"));

        // The local files have their own history.
        Files.createDirectories(local.resolve("album"));
        press("files-wide");
        await("no local files", () -> terminal().lookup("#local-table") != null);
        for (var folder : List.of(local, local.resolve("album"))) {
            run(() -> {
                field("local-path").setText(folder.toString());
                field("local-path").fireEvent(new javafx.event.ActionEvent());
            });
            await("not opened", () -> folder.equals(files().local().folder()));
        }
        run(() -> input.send(localTable(), sideButton(MouseButton.BACK)));
        await("not back", () -> local.equals(files().local().folder()));
        run(() -> input.send(localTable(), altBackSpace(true)));
        await("not forward", () -> local.resolve("album").equals(files().local().folder()));
        assertEquals("/documenti/vecchi", get(() -> field("files-path").getText()));
    }

    @Test
    void synchronizedBrowsingRepeatsEachMoveInTheOtherList() throws Exception {
        Files.createDirectories(local.resolve("documenti/vecchi"));
        openFiles();
        // Seen when the list comes back to this folder.
        Files.createDirectories(remote.resolve("solo-server"));
        press("files-wide");
        await("no local files", () -> terminal().lookup("#local-table") != null);
        openLocal(local);
        var toggle = (javafx.scene.control.ToggleButton) terminal().lookup("#files-sync-browse");
        assertEquals("Navigazione sincronizzata: cambiando cartella in una lista, l'altra fa lo stesso spostamento",
                get(toggle::getAccessibleText));
        run(toggle::fire);
        assertTrue(get(() -> files().isSyncBrowsing()));

        // Into a folder of the server, then of the computer, then up two levels from the server.
        select("documenti");
        key(KeyCode.ENTER);
        awaitNames("vecchi", "nota.txt");
        await("the local list did not follow", () -> local.resolve("documenti").equals(files().local().folder()));
        openLocal(local.resolve("documenti/vecchi"));
        await("the server did not follow", () -> "/documenti/vecchi".equals(files().folder()));
        run(() -> {
            field("files-path").setText("/");
            field("files-path").fireEvent(new javafx.event.ActionEvent());
        });
        await("the local list did not go up", () -> local.equals(files().local().folder()));
        assertEquals("", get(this::message));

        // A folder that the other list does not have stops it.
        select("solo-server");
        key(KeyCode.ENTER);
        await("still synchronized", () -> !files().isSyncBrowsing());
        assertTrue(get(this::message).startsWith("Navigazione sincronizzata disattivata: "), get(this::message));
        assertEquals(local, get(() -> files().local().folder()));
        openLocal(local.resolve("documenti"));
        assertEquals("/solo-server", get(() -> files().folder()));

        // The local list is not visible with the terminal, so it must not move by itself.
        run(toggle::fire);
        assertTrue(get(() -> files().isSyncBrowsing()));
        press("files-wide");
        assertFalse(get(() -> files().isSyncBrowsing()));
    }

    private void openLocal(Path folder) throws Exception {
        run(() -> {
            field("local-path").setText(folder.toString());
            field("local-path").fireEvent(new javafx.event.ActionEvent());
        });
        await("not opened", () -> folder.equals(files().local().folder()));
    }

    private static KeyEvent altBackSpace(boolean shift) {
        return new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.BACK_SPACE, shift, false, true, false);
    }

    private static MouseEvent sideButton(MouseButton button) {
        return new MouseEvent(MouseEvent.MOUSE_PRESSED, 3, 3, 3, 3, button, 1,
                false, false, false, false, false, false, false, false, false, true, null);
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
        // Skipping the only file that was chosen leaves nothing to transfer, so nothing starts.
        answers.conflict = Optional.of(Conflict.SKIP);
        answers.files = List.of(readme);
        int beforeSkip = rows();
        press("files-upload");
        await("no second question", () -> answers.questions.size() == 2);
        run(() -> { });
        assertEquals(beforeSkip, rows());
        assertEquals("ciao", Files.readString(remote.resolve("leggimi")));

        // With a new file too, the existing one is skipped and the new one is sent.
        var fresh = Files.writeString(local.resolve("nuovo.txt"), "fresco");
        answers.files = List.of(readme, fresh);
        press("files-upload");
        awaitDetails(0, "saltati: 1");
        assertEquals("ciao", Files.readString(remote.resolve("leggimi")));
        assertEquals("fresco", Files.readString(remote.resolve("nuovo.txt")));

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
        run(() -> removeButton(row(0)).fire());
        assertEquals(before - 1, rows());
    }

    @Test
    void startsNothingWhenSkippingLeavesNothingToTransfer() {
        assertTrue(FilesPane.allSkipped(Conflict.SKIP, List.of("a", "b"), List.of("a", "b"), 2));
        // A new file is still sent.
        assertFalse(FilesPane.allSkipped(Conflict.SKIP, List.of("a"), List.of("a", "c"), 2));
        // A folder that exists is merged, so it may receive new files.
        assertFalse(FilesPane.allSkipped(Conflict.SKIP, List.of("a", "cartella"), List.of("a"), 2));
        assertFalse(FilesPane.allSkipped(Conflict.REPLACE, List.of("a"), List.of("a"), 1));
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
        run(() -> localTable().getSelectionModel().clearAndSelect(1));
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
        run(() -> files().local().activate(localTable().files().getLast()));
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
        assertEquals(List.of("nuova"), get(() -> localTable().selected().stream()
                .map(app.tessilla.files.LocalFile::name).toList()));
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
            localTable().files().stream().filter(file -> file.folder()).map(FileTable.Entry::new)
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

    private void openManager() throws Exception {
        run(() -> terminal().toggleFileManager(tools));
        awaitNames("documenti", "leggimi");
        run(() -> {
            field("local-path").setText(local.toString());
            field("local-path").fireEvent(new javafx.event.ActionEvent());
        });
        await("the local folder did not open", () -> field("local-path").getText().equals(local.toString())
                && files().local().folder() != null && files().local().folder().equals(local));
    }

    private TextArea text() {
        return (TextArea) terminal().lookup("#editor-text");
    }

    @Test
    void disconnectingAsksBeforeItInterruptsTransfers() throws Exception {
        openFiles();
        var huge = local.resolve("disco.img");
        try (var file = new RandomAccessFile(huge.toFile(), "rw")) {
            file.setLength(20L * 1024 * 1024 * 1024);
        }
        answers.files = List.of(huge);
        press("files-upload");
        awaitDetails(0, " di 20");
        run(() -> terminal().disconnect());
        run(() -> terminal().reconnect());
        assertEquals(2, answers.questions.size(), "" + answers.questions);
        assertTrue(answers.questions.stream().allMatch(text -> text.contains("potranno riprendere")));
        assertTrue(get(() -> terminal().canDisconnect()), "a refusal must keep the connection");
        assertTrue(get(() -> terminal().lookup(".files-pane") != null), "a refusal must keep the pane");

        answers.confirmed = true;
        run(() -> terminal().disconnect());
        assertFalse(get(() -> terminal().canDisconnect()));
        assertTrue(get(() -> terminal().lookup(".files-pane") == null));
        assertTrue(get(() -> Focus.isInside(terminal().view())));
        await("still connected", () -> server.server.getActiveSessions().isEmpty());
        // Kept on purpose, to resume.
        try (var files = Files.list(remote)) {
            var parts = files.filter(file -> file.toString().endsWith(".part")).toList();
            assertEquals(1, parts.size());
            Files.delete(parts.getFirst());
        }
    }

    @Test
    void editsARemoteFileAndProtectsUnsavedText() throws Exception {
        openManager();
        select("leggimi");
        key(KeyCode.F4);
        await("no editor", () -> text() != null);
        assertEquals("ciao", get(() -> text().getText()));
        assertTrue(get(() -> Focus.isInside(text())));
        assertTrue(get(() -> terminal().lookup("#editor-save").isDisabled()));
        run(() -> text().setText("ciao a tutti\n"));
        Fx.save(Fx.snapshot(view), "editor-1-unsaved");
        run(() -> input.send(text(),
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.S, false, true, false, false)));
        await("not saved", () -> label("editor-status").isEmpty());
        assertEquals("ciao a tutti\n", Files.readString(remote.resolve("leggimi")));
        assertTrue(answers.questions.isEmpty());

        // Someone else changes the file: without a confirmation, both versions stay as they are.
        Files.writeString(remote.resolve("leggimi"), "di altri");
        run(() -> text().setText("mio"));
        press("editor-save");
        await("no question", () -> answers.questions.size() == 1);
        assertEquals("di altri", Files.readString(remote.resolve("leggimi")));
        assertEquals("mio", get(() -> text().getText()));
        assertEquals("Non salvato", get(() -> label("editor-status")));

        // Nothing that closes the editor may lose the text without asking.
        press("editor-close");
        run(() -> terminal().toggleFileManager(tools));

        // The ports are in a window of their own: they leave the editor where it is, and ask nothing.
        int asked = answers.questions.size();
        run(() -> terminal().toggleForwards(tools));
        assertEquals(asked, answers.questions.size(), "opening the ports must not touch the editor");
        assertEquals("mio", get(() -> text().getText()));
        run(() -> terminal().toggleForwards(tools));

        run(() -> terminal().restart());
        assertEquals(4, answers.questions.size(), "" + answers.questions);
        assertTrue(answers.questions.getLast().contains("non sono state salvate"));
        assertEquals("mio", get(() -> text().getText()));
        assertTrue(get(() -> files().isBusy()));

        var copy = local.resolve("copia.txt");
        answers.copy = Optional.of(copy);
        press("editor-copy");
        assertEquals("mio", Files.readString(copy));
        assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(
                Files.getPosixFilePermissions(copy)), "the copy can contain secrets of the server");

        answers.confirmed = true;
        press("editor-save");
        await("not replaced", () -> label("editor-status").isEmpty());
        assertEquals("mio", Files.readString(remote.resolve("leggimi")));
        press("editor-close");
        awaitNames("documenti", "leggimi");
        assertTrue(get(() -> Focus.isInside(table())));
        assertFalse(get(() -> files().isBusy()));

        // The control would silently drop this character, so the file must not be opened.
        Files.writeString(remote.resolve("leggimi"), "colore \u001b[31m");
        select("leggimi");
        key(KeyCode.F4);
        await("no error", () -> message().contains("non può conservare"));
        assertTrue(get(() -> text() == null));
    }

    @Test
    void editsWithAnExternalEditorAndUploadsEverySave() throws Exception {
        run(() -> tools.editors().set(EditorSettings.DEFAULT.withEditors(List.of(
                new Editor("Prova", "prova-editor --wait {file} --fine", "*.txt;LEGGIMI"), Editor.INTERNAL))));
        openManager();
        select("leggimi");
        key(KeyCode.F4);
        await("not started", () -> launched.size() == 1);
        var command = launched.getFirst();
        assertEquals("prova-editor", command.get(0));
        assertEquals("--wait", command.get(1));
        assertEquals("--fine", command.get(3));
        var copy = Path.of(command.get(2));
        assertEquals("leggimi", copy.getFileName().toString(), "the program recognizes files by their name");
        assertTrue(copy.startsWith(directory.resolve("appunti")));
        assertEquals("ciao", Files.readString(copy));
        assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(
                Files.getPosixFilePermissions(copy)), "the copy can contain secrets of the server");
        assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(
                Files.getPosixFilePermissions(copy.getParent())));

        // Every save of the program reaches the server, without questions.
        Files.writeString(copy, "ciao dal mio editor\n");
        await("not uploaded", () -> Files.readString(remote.resolve("leggimi")).equals("ciao dal mio editor\n"));
        await("not shown", () -> label("files-edit-status").startsWith("/leggimi caricato sul server alle "));
        Fx.save(Fx.snapshot(view), "external-editor-uploaded");
        Files.writeString(copy, "seconda versione\n");
        await("not uploaded again", () -> Files.readString(remote.resolve("leggimi")).equals("seconda versione\n"));
        assertEquals(List.of(), answers.questions);
        await("not listed", () -> files().log().entries().stream()
                .filter(entry -> entry.action().equals("Carica file modificato")).count() == 2);

        // Opening it again uses the same copy. The file stays selected, though its size changed.
        key(KeyCode.F4);
        await("not started again", () -> launched.size() == 2);
        assertEquals(copy.toString(), launched.get(1).get(2));

        // Someone else changed it: only a confirmation replaces their version.
        Files.writeString(remote.resolve("leggimi"), "di altri");
        Files.writeString(copy, "terza versione\n");
        await("no question", () -> answers.questions.size() == 1);
        assertTrue(answers.questions.getFirst().contains("leggimi"), answers.questions.getFirst());
        assertEquals("di altri", Files.readString(remote.resolve("leggimi")));
        await("not explained", () -> label("files-edit-status").contains("non è stato caricato"));
        answers.confirmed = true;
        Files.writeString(copy, "quarta versione\n");
        await("not replaced", () -> Files.readString(remote.resolve("leggimi")).equals("quarta versione\n"));

        // Other editors, from the menu.
        answers.text = Optional.of("altro-editor -n");
        run(() -> showMenu(_ -> fireMenuNow("files-menu-edit-with")));
        await("not started with the command", () -> launched.size() == 3);
        assertEquals(List.of("altro-editor", "-n", copy.toString()), launched.get(2));
        run(() -> showMenu(_ -> fireMenuNow("files-menu-edit-configure")));
        assertEquals(1, configured);
        run(() -> showMenu(_ -> fireMenuNow("files-menu-edit-internal")));
        await("no internal editor", () -> text() != null);
        assertEquals("quarta versione\n", get(() -> text().getText()));
        press("editor-close");

        launchProblem = "programma assente";
        run(() -> showMenu(_ -> fireMenuNow("files-menu-editor-0")));
        await("no problem shown", () -> message().contains("programma assente"));
        assertTrue(message().contains("Prova"), message());

        // The copy is deleted with the file manager.
        run(() -> terminal().toggleFileManager(tools));
        await("copy left behind", () -> !Files.exists(copy.getParent()));
    }

    @Test
    void comparesAndSynchronizesOnlyWhatIsConfirmed() throws Exception {
        Files.writeString(local.resolve("nuovo.txt"), "nuovo");
        var older = Files.writeString(local.resolve("leggimi"), "versione vecchia");
        Files.setLastModifiedTime(older, java.nio.file.attribute.FileTime.fromMillis(1_600_000_000_000L));
        openManager();
        press("files-sync");
        assertTrue(get(() -> terminal().lookup("#sync-apply").isDisabled()));
        press("sync-compare");
        await("no result", () -> syncRows().size() == 2);
        assertEquals(List.of("leggimi false", "nuovo.txt true"), get(this::syncChoices),
                "a newer file must not be replaced unless it is chosen");
        run(() -> ((CheckBox) terminal().lookup("#sync-delete")).setSelected(true));
        assertEquals(List.of("documenti true", "documenti/nota.txt true", "documenti/vecchi true",
                "leggimi false", "nuovo.txt true"), get(this::syncChoices));
        press("sync-all");
        assertTrue(get(this::syncChoices).contains("leggimi false"));
        Fx.save(Fx.snapshot(view), "sync-1-preview");

        press("sync-apply");
        assertTrue(answers.questions.getLast().contains("Da eliminare definitivamente: 3"),
                answers.questions.getLast());
        assertTrue(Files.exists(remote.resolve("documenti/nota.txt")), "a refusal must change nothing");
        assertFalse(Files.exists(remote.resolve("nuovo.txt")));

        // Changing an option removes the old results, so they cannot be applied by mistake.
        run(() -> ((CheckBox) terminal().lookup("#sync-size-only")).setSelected(true));
        assertEquals(List.of(), get(this::syncChoices));
        assertTrue(get(() -> terminal().lookup("#sync-apply").isDisabled()));
        run(() -> ((CheckBox) terminal().lookup("#sync-size-only")).setSelected(false));
        press("sync-compare");
        await("no result", () -> syncRows().size() == 5);
        answers.confirmed = true;
        press("sync-apply");
        awaitDetails(0, "Completato");
        awaitNames("leggimi", "nuovo.txt");
        assertEquals("ciao", Files.readString(remote.resolve("leggimi")));
        assertFalse(Files.exists(remote.resolve("documenti")));
    }

    @SuppressWarnings("unchecked")
    private List<SyncPane.Row> syncRows() {
        var found = (TableView<SyncPane.Row>) terminal().lookup("#sync-table");
        return found == null ? List.of() : List.copyOf(found.getItems());
    }

    private List<String> syncChoices() {
        return syncRows().stream().map(row -> row.difference().path() + " " + row.chosenProperty().get()).toList();
    }

    @Test
    void changesPermissionsAfterAConfirmationForFolders() throws Exception {
        openManager();
        var note = remote.resolve("documenti/nota.txt");
        var before = permissions(note);
        select("documenti");
        answers.attributes = Optional.of(new AttributeChange(OptionalInt.of(0640), "", "", true));
        key(KeyCode.F9);
        assertTrue(answers.questions.getLast().contains("contenuto"));
        Thread.sleep(300);
        assertEquals(before, permissions(note), "a refusal must change nothing");
        answers.confirmed = true;
        key(KeyCode.F9);
        await("not changed", () -> permissions(note).equals("rw-r-----"));
        await("not changed", () -> permissions(remote.resolve("documenti")).equals("rwxr-x---"));

        Files.createSymbolicLink(remote.resolve("link"), Path.of("leggimi"));
        press("files-refresh");
        awaitNames("documenti", "leggimi", "link");
        select("link");
        key(KeyCode.F9);
        assertTrue(get(this::message).contains("link"));
    }

    private static String permissions(Path file) throws IOException {
        return java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(file));
    }

    @Test
    void attributesChangeOnlyWhatWasAsked() throws Exception {
        var one = file("a", 0644);
        var same = get(() -> new AttributeForm(List.of(one)));
        run(() -> {
            assertEquals(new AttributeChange(OptionalInt.of(0644), "", "", false), same.toChange());
            ((CheckBox) same.lookup("#attributes-bit-4")).setSelected(true);
            assertEquals("664", ((TextField) same.lookup("#attributes-octal")).getText());
            ((TextField) same.lookup("#attributes-octal")).setText("750");
            assertTrue(((CheckBox) same.lookup("#attributes-bit-2")).isSelected());
            assertFalse(((CheckBox) same.lookup("#attributes-bit-4")).isSelected());
            assertTrue(same.lookup("#attributes-contents").isDisabled());
        });
        for (var wrong : List.of("", "8", "789", "0644", "64")) {
            run(() -> ((TextField) same.lookup("#attributes-octal")).setText(wrong));
            assertThrows(java.util.concurrent.ExecutionException.class, () -> Fx.call(same::toChange), wrong);
        }
        // Files with different permissions keep them, unless the user asks to change them.
        var different = get(() -> new AttributeForm(List.of(one, file("b", 0600))));
        assertThrows(java.util.concurrent.ExecutionException.class, () -> Fx.call(different::toChange));
        run(() -> ((TextField) different.lookup("#attributes-owner")).setText(" www-data "));
        assertEquals(new AttributeChange(OptionalInt.empty(), "www-data", "", false), get(different::toChange));
        for (var wrong : List.of("-R", "a:b", "a b", "a;b", "$(x)")) {
            run(() -> ((TextField) different.lookup("#attributes-group")).setText(wrong));
            assertThrows(java.util.concurrent.ExecutionException.class, () -> Fx.call(different::toChange), wrong);
        }
        run(() -> {
            same.applyCss();
            var scene = new Scene(new javafx.scene.layout.StackPane(same));
            new Themes().install(scene);
        });
        Fx.save(Fx.snapshot(get(() -> same.getScene().getRoot())), "attributes-1");
    }

    private static app.tessilla.files.RemoteFile file(String name, int permissions) {
        return new app.tessilla.files.RemoteFile(name, "/" + name, false, false, true, 1,
                java.time.Instant.EPOCH, permissions, "anna");
    }

    @Test
    void remembersFavoriteFoldersAndTheLastLocalOne() throws Exception {
        openManager();
        select("documenti");
        key(KeyCode.ENTER);
        awaitNames("vecchi", "nota.txt");
        choosePlace("files-places", "Aggiungi questa cartella ai preferiti");
        choosePlace("local-places", "Aggiungi questa cartella ai preferiti");
        assertEquals(List.of("/documenti"), tools.places().remote(""));
        assertEquals(List.of(local.toString()), tools.places().local());
        key(KeyCode.BACK_SPACE);
        awaitNames("documenti", "leggimi");
        choosePlace("files-places", "/documenti");
        awaitNames("vecchi", "nota.txt");
        choosePlace("files-places", "Togli questa cartella dai preferiti");
        assertEquals(List.of(), tools.places().remote(""));

        // The menu follows the chosen order. A folder in both lists is shown only once.
        answers.favorites = _ -> new Favorites(List.of("/z", "/documenti"), List.of("/documenti", "/etc"));
        answers.toOpen = Optional.of("/");
        choosePlace("files-places", "Gestisci preferiti…");
        awaitNames("documenti", "leggimi");
        assertEquals(List.of("/z", "/documenti", "/etc"), get(() -> {
            var button = (PlacesButton) terminal().lookup("#files-places");
            button.refresh();
            return button.getItems().stream().map(javafx.scene.control.MenuItem::getText)
                    .filter(text -> text != null && text.startsWith("/")).toList();
        }));
        answers.toOpen = Optional.empty();
        answers.favorites = current -> new Favorites(current.own().reversed(), List.of());
        tools.places().setLocal("/tmp", true);
        choosePlace("local-places", "Gestisci preferiti…");
        assertEquals(List.of("/tmp", local.toString()), tools.places().local());
        assertEquals(List.of("/documenti", "/etc"), tools.places().favorites("").shared());

        press("files-close");
        await("not remembered", () -> tools.places().lastLocal("").equals(Optional.of(local.toString())));
        run(() -> terminal().toggleFileManager(tools));
        await("another folder", () -> files().local().folder() != null && files().local().folder().equals(local));

        // A folder that was deleted in the meantime is not a problem.
        press("files-close");
        await("not remembered", () -> tools.places().lastLocal("").isPresent());
        tools.places().setLastLocal("", directory.resolve("manca").toString());
        run(() -> terminal().toggleFileManager(tools));
        await("no folder", () -> files().local().folder() != null
                && files().local().folder().equals(Path.of(System.getProperty("user.home")).toRealPath()));
    }

    @Test
    void movesAmongFoldersWithTheBar() throws Exception {
        openManager();
        Files.writeString(remote.resolve("documenti/vecchi/a.txt"), "a");
        assertEquals("/", get(() -> folderMenu("files").getText()));
        assertEquals(List.of(true, true, false, false), get(() -> disabled("files-up", "files-root", "files-home",
                "files-refresh")));
        typePath("files-path", "/documenti/vecchi");
        awaitNames("a.txt");
        assertEquals("vecchi", get(() -> folderMenu("files").getText()));
        assertEquals(List.of("/", "documenti", "vecchi"),
                get(() -> folderMenu("files").getItems().stream().map(item -> item.getText()).toList()));
        assertTrue(get(() -> folderMenu("files").getItems().getLast().isDisable()), "this folder is already open");
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> themes.set(theme));
            Thread.sleep(300);
            Fx.save(Fx.snapshot(view), "files-navigation-" + theme);
        }

        run(() -> folderMenu("files").getItems().get(1).fire());
        awaitNames("vecchi", "nota.txt");
        press("files-up");
        awaitNames("documenti", "leggimi");
        typePath("files-path", "/documenti/vecchi");
        awaitNames("a.txt");
        press("files-root");
        awaitNames("documenti", "leggimi");
        typePath("files-path", "/documenti");
        awaitNames("vecchi", "nota.txt");
        press("files-home");
        awaitNames("documenti", "leggimi");
        Files.writeString(remote.resolve("nuovo"), "");
        press("files-refresh");
        awaitNames("documenti", "leggimi", "nuovo");
        choosePlace("files-places", "Vai a una cartella…");
        await("the path is not ready to type", () -> stage.getScene().getFocusOwner() == field("files-path")
                && field("files-path").getSelectedText().equals("/"));

        // The same on this computer.
        Files.createDirectories(local.resolve("uno/due"));
        typePath("local-path", local.resolve("uno/due").toString());
        awaitLocal();
        // The empty listing comes before the folder: on a slow machine the menu still named the one
        // we came from.
        await("not in uno/due", () -> local.resolve("uno/due").equals(files().local().folder()));
        assertEquals("due", get(() -> folderMenu("local").getText()));
        assertEquals("/", get(() -> folderMenu("local").getItems().getFirst().getText()));
        press("local-up");
        awaitLocal("due");
        run(() -> folderMenu("local").getItems().get(folderMenu("local").getItems().size() - 2).fire());
        await("not in the folder above", () -> local.equals(files().local().folder()));
        press("local-root");
        await("not in the root", () -> Path.of("/").equals(files().local().folder()));
        assertEquals(List.of(true, true), get(() -> disabled("local-up", "local-root")));
        assertFalse(get(() -> localTable().getItems().stream().anyMatch(FileTable.Up.class::isInstance)));
    }

    @Test
    void theRowOfTheFolderAboveAlwaysComesFirstAndOpensIt() throws Exception {
        openManager();
        assertFalse(get(() -> table().getItems().getFirst() instanceof FileTable.Up), "the root has none above");
        typePath("files-path", "/documenti");
        awaitNames("vecchi", "nota.txt");
        for (int column = 0; column < 5; column++) {
            for (var order : TableColumn.SortType.values()) {
                int index = column;
                run(() -> {
                    var chosen = table().getColumns().get(index);
                    chosen.setSortType(order);
                    table().getSortOrder().setAll(List.of(chosen));
                    table().sort();
                });
                assertTrue(get(() -> table().getItems().getFirst() instanceof FileTable.Up), column + " " + order);
                assertEquals("vecchi", names().getFirst(), "folders come before files");
            }
        }
        run(() -> field("files-filter").setText("niente"));
        assertEquals(List.of(), names());
        assertEquals(1, get(() -> table().getItems().size()).intValue(), "the filter must not hide it");
        run(() -> table().getSelectionModel().clearAndSelect(0));
        key(KeyCode.ENTER);
        awaitNames("documenti", "leggimi");

        typePath("files-path", "/documenti");
        awaitNames("vecchi", "nota.txt");
        doubleClick(table());
        awaitNames("documenti", "leggimi");
        var parent = local.getParent();
        doubleClick(localTable());
        await("not in the folder above", () -> parent.equals(files().local().folder()));
    }

    /** Anything else could delete or copy the folder above, with everything in it. */
    @Test
    void theRowOfTheFolderAboveIsNeverUsedAsAFile() throws Exception {
        openManager();
        typePath("files-path", "/documenti");
        awaitNames("vecchi", "nota.txt");
        Files.createDirectories(local.resolve("dentro"));
        Files.writeString(local.resolve("dentro/file"), "x");
        typePath("local-path", local.resolve("dentro").toString());
        awaitLocal("file");

        // Alone, it is as if nothing was selected.
        run(() -> {
            table().getSelectionModel().clearAndSelect(0);
            localTable().getSelectionModel().clearAndSelect(0);
        });
        assertEquals(List.of(), get(() -> table().selected()));
        assertEquals(List.of(), get(() -> localTable().selected()));
        assertEquals(List.of(true, true, true, true),
                get(() -> disabled("files-copy", "local-upload", "local-rename", "local-delete")));
        answers.name = Optional.of("rinominata");
        for (var code : List.of(KeyCode.DELETE, KeyCode.F2, KeyCode.F4, KeyCode.F5, KeyCode.F9)) {
            send(table(), code);
            send(localTable(), code);
        }
        Thread.sleep(300);
        assertEquals(List.of(), answers.questions);
        assertEquals(0, rows());

        // With everything selected, only the files are deleted.
        run(() -> {
            table().getSelectionModel().selectAll();
            localTable().getSelectionModel().selectAll();
        });
        assertEquals(3, get(() -> table().getSelectionModel().getSelectedItems().size()).intValue());
        assertEquals(2, get(() -> table().selected().size()).intValue());
        assertEquals(1, get(() -> localTable().selectedCount().get()).intValue());
        answers.confirmed = true;
        send(table(), KeyCode.DELETE);
        awaitNames();
        send(localTable(), KeyCode.DELETE);
        awaitLocal();
        assertEquals(2, answers.questions.size());
        assertTrue(answers.questions.stream().noneMatch(question -> question.contains("..")), "" + answers.questions);
        assertEquals("ciao", Files.readString(remote.resolve("leggimi")));
        assertTrue(Files.isDirectory(remote.resolve("documenti")));
        assertTrue(Files.isDirectory(local.resolve("dentro")));
        // Only the row of the folder above is left.
        assertEquals(1, get(() -> table().getItems().size()).intValue());
    }

    private javafx.scene.control.MenuButton folderMenu(String side) {
        return (javafx.scene.control.MenuButton) terminal().lookup("#" + side + "-folder");
    }

    private List<Boolean> disabled(String... ids) {
        return java.util.Arrays.stream(ids).map(id -> terminal().lookup("#" + id).isDisabled()).toList();
    }

    private void typePath(String id, String path) throws Exception {
        run(() -> {
            field(id).setText(path);
            field(id).fireEvent(new javafx.event.ActionEvent());
        });
    }

    /** Double click on the first row. */
    private void doubleClick(FileTable<?> table) throws Exception {
        run(() -> {
            view.applyCss();
            view.layout();
            var row = table.lookupAll(".table-row-cell").stream().map(javafx.scene.control.TableRow.class::cast)
                    .filter(candidate -> candidate.getIndex() == 0).findFirst().orElseThrow();
            var point = row.localToScene(5, 5);
            input.send(row, new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_CLICKED,
                    point.getX(), point.getY(), 0, 0, javafx.scene.input.MouseButton.PRIMARY, 2,
                    false, false, false, false, false, false, false, false, false, true, null));
        });
    }

    private void choosePlace(String id, String text) throws Exception {
        run(() -> {
            var button = (PlacesButton) terminal().lookup("#" + id);
            button.refresh();
            button.getItems().stream().filter(item -> text.equals(item.getText())).findFirst()
                    .orElseThrow(() -> new AssertionError("No item " + text)).fire();
        });
    }

    @Test
    void showsTheProgressOfEachFileAndFollowsTheLimit() throws Exception {
        openFiles();
        var huge = new ArrayList<Path>();
        for (var name : List.of("uno.img", "due.img", "tre.img", "quattro.img")) {
            var path = local.resolve(name);
            try (var file = new RandomAccessFile(path.toFile(), "rw")) {
                file.setLength(5L * 1024 * 1024 * 1024);
            }
            huge.add(path);
        }
        run(() -> tools.transfers().set(3));
        answers.files = huge;
        press("files-upload");
        await("not three lines", () -> lines().size() == 3);
        assertTrue(get(() -> details(0)).contains("3 file insieme"), get(() -> details(0)));
        assertEquals(List.of("uno.img", "due.img", "tre.img"), get(() -> lines().stream()
                .map(ActiveFilesList.Line::name).sorted(java.util.Comparator.comparing(
                        List.of("uno.img", "due.img", "tre.img", "quattro.img")::indexOf)).toList()));
        await("no progress", () -> lines().stream().allMatch(line -> line.progress() > 0 && line.progress() < 1));
        var before = get(() -> lines().stream().map(ActiveFilesList.Line::name).toList());
        await("some files cannot be seen without scrolling", this::allLinesAreVisible);

        // A higher limit starts another file at once, and the others keep their lines.
        run(() -> tools.transfers().set(6));
        await("not four lines", () -> lines().size() == 4);
        await("some files cannot be seen without scrolling", this::allLinesAreVisible);
        Fx.save(Fx.snapshot(view), "transfers-each-file");
        assertEquals(before, get(() -> lines().stream().map(ActiveFilesList.Line::name).toList()).subList(0, 3));
        run(() -> tools.transfers().set(1));
        Thread.sleep(600);
        assertEquals(4, get(() -> lines().size()), "files that started must not be interrupted");

        run(() -> button(row(0), "Annulla").fire());
        awaitDetails(0, "Annullato");
        assertEquals(0, get(() -> lines().size()));
        assertFalse(get(() -> row(0).lookup("#transfer-active").isVisible()));

        // For a single file, the main bar says the same.
        answers.files = List.of(huge.getFirst());
        press("files-upload");
        awaitDetails(0, "uno.img");
        Thread.sleep(600);
        assertEquals(0, get(() -> lines().size()));
        run(() -> button(row(0), "Annulla").fire());
        awaitDetails(0, "Annullato");
    }

    @Test
    void showsAtOnceThatFilesWereDroppedAndAsksOnlyOnce() throws Exception {
        openFiles();
        var readme = Files.writeString(local.resolve("leggimi"), "nuovo");
        var other = Files.writeString(local.resolve("altro"), "altro");
        var both = List.of(readme, other);

        run(() -> files().dropFiles(List.of(Path.of("/"))));
        assertTrue(get(this::message).startsWith("Non si può caricare un intero disco"), get(this::message));
        assertEquals(0, get(() -> checks().size()));

        // The server takes its time.
        var answer = holdRequests();
        run(() -> {
            files().dropFiles(both);
            assertEquals(1, checks().size(), "it must appear before the server answers");
            files().dropFiles(both.reversed());
            assertEquals(1, checks().size(), "the same files again");
        });
        assertEquals(List.of("Carica: 2 elementi", "Annulla", "Controllo dei file già presenti…"),
                get(this::checkTexts));
        await("the whole check must be visible", () -> {
            var list = (javafx.scene.control.ScrollPane) terminal().lookup("#files-transfers");
            return checks().getFirst().getHeight() > 60
                    && list.getViewportBounds().getHeight() >= checks().getFirst().getHeight();
        });
        Fx.save(Fx.snapshot(view), "transfers-check");
        assertEquals(List.of(), answers.questions);
        var during = new ArrayList<String>();
        answers.whileAsking = () -> {
            files().dropFiles(both);
            during.add("" + checks().size());
            during.addAll(checkTexts());
        };
        answers.conflict = Optional.of(Conflict.REPLACE);
        answer.countDown();
        awaitDetails(0, "Completato");
        assertEquals(List.of("1", "Carica: 2 elementi", "Annulla", "In attesa della tua scelta"), during);
        awaitNames("documenti", "altro", "leggimi");
        assertEquals("nuovo", Files.readString(remote.resolve("leggimi")));
        assertEquals(1, answers.questions.size(), "" + answers.questions);
        assertEquals(1, rows());
        assertEquals(0, get(() -> checks().size()));

        // Giving up leaves nothing in the list, and the same files can be dropped again.
        answers.whileAsking = () -> { };
        answers.conflict = Optional.empty();
        for (int i = 2; i <= 3; i++) {
            int asked = i;
            run(() -> files().dropFiles(both));
            await("no question", () -> answers.questions.size() == asked && checks().isEmpty());
        }
        assertEquals(1, rows());

        // Cancelling before the answer: no question and no transfer. Other files are not affected.
        answer = holdRequests();
        var fresh = Files.writeString(local.resolve("terzo"), "terzo");
        run(() -> {
            files().dropFiles(both);
            files().dropFiles(List.of(fresh));
            assertEquals(2, checks().size(), "different files");
            button(checks().stream().filter(check -> check.isFor(both, "/")).findFirst().orElseThrow(), "Annulla")
                    .fire();
            assertEquals(1, checks().size());
        });
        answer.countDown();
        awaitNames("documenti", "altro", "leggimi", "terzo");
        assertEquals(3, answers.questions.size());
        assertEquals(2, rows());

        // A problem is reported in place of the check: here the server refuses a new channel.
        server.server.setSubsystemFactories(List.of());
        run(() -> {
            files().request(files -> {
                files.close();
                return true;
            }, _ -> { }, _ -> { });
            files().dropFiles(List.of(fresh));
            assertEquals(1, checks().size());
        });
        await("no problem", () -> checks().isEmpty() && !message().isEmpty());
        assertEquals(3, answers.questions.size());
        assertEquals(2, rows());
    }

    /** Keeps the requests of the pane waiting, like a slow server, until the answer is released. */
    private java.util.concurrent.CountDownLatch holdRequests() throws Exception {
        var answer = new java.util.concurrent.CountDownLatch(1);
        run(() -> files().request(_ -> {
            try {
                return answer.await(20, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new java.io.IOException(e);
            }
        }, _ -> { }, _ -> { }));
        return answer;
    }

    private List<UploadCheck> checks() {
        // The list adds its contents only with its style.
        terminal().applyCss();
        return terminal().lookupAll(".upload-check").stream().map(UploadCheck.class::cast).toList();
    }

    private List<String> checkTexts() {
        var check = checks().getFirst();
        var top = ((javafx.scene.layout.Pane) check.getChildren().getFirst()).getChildren();
        return java.util.stream.Stream.concat(top.stream(), check.getChildren().stream())
                .filter(javafx.scene.control.Labeled.class::isInstance)
                .map(node -> ((javafx.scene.control.Labeled) node).getText()).toList();
    }

    /** A small file can be copied before its row exists, and what follows its end must still happen. */
    @Test
    void aTransferThatEndsBeforeItsRowIsStillNoticedOnce() throws Exception {
        openFiles();
        answers.files = List.of(Files.writeString(local.resolve("breve.txt"), "breve"));
        press("files-upload");
        awaitDetails(0, "Completato");
        run(() -> {
            var late = new TransferRow(((TransferRow) row(0)).transfer(), null);
            assertTrue(late.update());
            assertFalse(late.update());
        });
    }

    @Test
    void showsTheTimeOfATransfer() throws Exception {
        var times = new java.util.LinkedHashMap<Long, String>();
        times.put(0L, "meno di 1 s");
        times.put(999L, "meno di 1 s");
        times.put(1_000L, "1 s");
        times.put(59_999L, "59 s");
        times.put(60_000L, "1 min 00 s");
        times.put(3_599_000L, "59 min 59 s");
        times.put(3_600_000L, "1 h 00 min 00 s");
        times.put(90_125_000L, "25 h 02 min 05 s");
        times.forEach((millis, text) ->
                assertEquals(text, TransferRow.time(java.time.Duration.ofMillis(millis))));

        openFiles();
        answers.files = List.of(Files.writeString(local.resolve("breve.txt"), "breve"));
        press("files-upload");
        awaitDetails(0, "Completato");
        assertTrue(get(() -> details(0)).matches("Completato: 5 B, file: 1, tempo: .+ s"), get(() -> details(0)));
        Fx.save(Fx.snapshot(view), "transfers-time");

        var huge = local.resolve("lungo.img");
        try (var file = new RandomAccessFile(huge.toFile(), "rw")) {
            file.setLength(20L * 1024 * 1024 * 1024);
        }
        answers.files = List.of(huge);
        press("files-upload");
        awaitDetails(0, "/s · 1 s");
        awaitDetails(0, "/s · 2 s");
        run(() -> button(row(0), "Annulla").fire());
        awaitDetails(0, "Annullato, tempo: ");
    }

    @Test
    void filesKeepTheirLinesWhenOthersEnd() throws Exception {
        run(() -> {
            var list = new ActiveFilesList();
            list.show(List.of(active(1, "a", 0), active(2, "b", 50), active(3, "c", 100)));
            assertEquals(List.of("a", "b", "c"), list.lines().stream().map(ActiveFilesList.Line::name).toList());
            assertEquals(0.5, list.lines().get(1).progress());
            // Nothing takes the line of the first file yet, but the others stay where they are.
            list.show(List.of(active(3, "c", 100), active(2, "b", 60)));
            assertEquals(3, list.getChildren().size());
            assertEquals(List.of("b", "c"), list.lines().stream().map(ActiveFilesList.Line::name).toList());
            assertFalse(list.getChildren().getFirst().isVisible());
            // Another file, even with the same name, takes the free line.
            list.show(List.of(active(2, "b", 70), active(3, "c", 100), active(4, "b", 10)));
            assertEquals(List.of("b", "b", "c"), list.lines().stream().map(ActiveFilesList.Line::name).toList());
            assertEquals(0.1, list.lines().getFirst().progress());
            list.show(List.of(new app.tessilla.files.Transfer.ActiveFile(5, "vuoto\u202E", 0, 0)));
            assertEquals("vuoto\uFFFD", list.lines().getFirst().name());
            assertEquals(0, list.lines().getFirst().progress());
            list.clear();
            assertFalse(list.isVisible());
        });
    }

    private static app.tessilla.files.Transfer.ActiveFile active(long id, String name, long bytes) {
        return new app.tessilla.files.Transfer.ActiveFile(id, name, bytes, 100);
    }

    private boolean allLinesAreVisible() {
        var list = terminal().lookup("#files-transfers");
        var area = list.localToScene(list.getBoundsInLocal());
        return lines().stream().allMatch(line -> area.contains(line.localToScene(line.getLayoutBounds())));
    }

    /** Even the greatest number of files must fit, with room for them to be read. */
    @Test
    void theGreatestNumberOfFilesFitsInBothThemes() throws Exception {
        for (var theme : List.of(app.tessilla.settings.Theme.LIGHT, app.tessilla.settings.Theme.DARK)) {
            var themes = new Themes();
            var list = get(ActiveFilesList::new);
            run(() -> {
                themes.set(theme);
                var row = new javafx.scene.layout.VBox(list);
                row.getStyleClass().add("transfer-row");
                var root = new javafx.scene.layout.VBox(row);
                root.getStyleClass().add("files-pane");
                root.getStylesheets().add(
                        TerminalPane.class.getResource("terminal-pane.css").toExternalForm());
                themes.install(new Scene(root, 700, 260));
                var files = new ArrayList<app.tessilla.files.Transfer.ActiveFile>();
                for (int i = 1; i <= app.tessilla.settings.Settings.MAX_TRANSFERS; i++) {
                    files.add(active(i, i == 2 ? "un nome molto lungo ".repeat(12) : "file-" + i + ".jar", i * 12L));
                }
                list.show(files);
                root.applyCss();
                root.layout();
                assertTrue(list.getHeight() > 0 && list.getHeight() < 230, "height: " + list.getHeight());
                for (var line : list.lines()) {
                    assertTrue(line.getWidth() <= root.getWidth(), "too wide: " + line.name());
                }
                assertEquals(1, list.lines().stream().map(line -> line.lookup(".progress-bar"))
                        .map(bar -> bar.getLayoutX() + " " + bar.getLayoutBounds().getWidth()).distinct().count(),
                        "the bars are not in line");
            });
            Fx.save(Fx.snapshot(get(() -> list.getScene().getRoot())), "transfers-lines-" + theme);
        }
    }

    /** The files shown under the newest transfer. */
    private List<ActiveFilesList.Line> lines() {
        return transferRows().isEmpty() ? List.of()
                : ((ActiveFilesList) row(0).lookup("#transfer-active")).lines();
    }

    @Test
    void pausesAndResumesWithTheButtons() throws Exception {
        openFiles();
        var huge = local.resolve("disco.img");
        try (var file = new RandomAccessFile(huge.toFile(), "rw")) {
            file.setLength(20L * 1024 * 1024 * 1024);
        }
        answers.files = List.of(huge);
        press("files-upload");
        awaitDetails(0, " di 20");
        run(() -> button(row(0), "Pausa").fire());
        awaitDetails(0, "In pausa");
        assertTrue(Files.list(remote).anyMatch(file -> file.toString().endsWith(".part")));
        Fx.save(Fx.snapshot(view), "transfers-paused");
        run(() -> button(row(0), "Riprendi").fire());
        awaitDetails(0, " di 20");
        assertEquals(1, rows(), "the new attempt must take the place of the old one");
        run(() -> button(row(0), "Pausa").fire());
        awaitDetails(0, "In pausa");
        run(() -> removeButton(row(0)).fire());
        assertEquals(0, rows());
        await("incomplete file left behind", () -> {
            try (var files = Files.list(remote)) {
                return files.noneMatch(file -> file.toString().endsWith(".part"));
            }
        });
    }

    private String label(String id) {
        return ((Label) terminal().lookup("#" + id)).getText();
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
    private FileTable<app.tessilla.files.LocalFile> localTable() {
        return (FileTable<app.tessilla.files.LocalFile>) terminal().lookup("#local-table");
    }

    private List<String> localNames() {
        return get(this::localNamesNow);
    }

    private List<String> localNamesNow() {
        return localTable() == null ? List.of()
                : localTable().files().stream().map(app.tessilla.files.LocalFile::name).toList();
    }

    private void awaitLocal(String... expected) throws Exception {
        assertTrue(Fx.waitUntil(() -> localNames().equals(List.of(expected)), 10_000),
                () -> "local files: " + localNames().size() + ", message: " + get(this::message));
    }

    private void selectLocal(String name) throws Exception {
        run(() -> {
            localTable().getSelectionModel().clearSelection();
            localTable().getSelectionModel().select(localTable().files().stream()
                    .filter(file -> file.name().equals(name)).findFirst().map(FileTable.Entry::new).orElseThrow());
        });
    }

    private void send(Node target, KeyCode code) throws Exception {
        run(() -> input.send(target, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false)));
    }

    @Test
    void theHeaderHasAButtonForEachOfTheThreeTools() throws Exception {
        // They are off until the session can do what they ask, and the menu agrees with them.
        for (var id : List.of("pane-files", "pane-file-manager", "pane-forwards")) {
            var button = (Button) get(() -> view.lookup("#" + id));
            assertNotNull(button, id + " is missing from the header");
            assertFalse(get(button::isDisabled), id + " must work on an open connection");
        }
        run(() -> ((Button) view.lookup("#pane-forwards")).fire());
        assertNotNull(get(() -> forwardsRoot().lookup("#forwards-start")), "the ports did not open");
        run(() -> ((Button) view.lookup("#pane-forwards")).fire());

        run(() -> ((Button) view.lookup("#pane-files")).fire());
        assertNotNull(get(() -> terminal().lookup("#files-table")), "the files did not open");
    }

    @Test
    void showsAndChangesPortsOfTheOpenConnection() throws Exception {
        int port;
        try (var probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        run(() -> view.paneMenu(pane).getItems().get(1).fire());
        pressPort("forwards-start");
        assertTrue(portMessage().contains("porte"));
        run(() -> {
            portField("forward-bind-port").setText(Integer.toString(port));
            portField("forward-target-port").setText(Integer.toString(server.port()));
        });
        pressPort("forwards-start");
        await("the port is not active", () -> portRows().size() == 1 && text(portRows().getFirst()).contains("Attiva"));
        Fx.save(Fx.snapshot(get(this::forwardsRoot)), "forwards-1-active");
        try (var socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            socket.setSoTimeout(5_000);
            assertEquals("SSH-2.0", new String(socket.getInputStream().readNBytes(7)));
        }

        // A port for other computers needs a confirmation. Refusing it changes nothing.
        run(() -> {
            portField("forward-bind-host").setText("0.0.0.0");
            portField("forward-bind-port").setText("1");
            portField("forward-target-port").setText("22");
        });
        pressPort("forwards-start");
        assertTrue(answers.questions.getLast().contains("altri computer"));
        assertEquals(1, get(() -> portRows().size()));
        assertEquals("1", get(() -> portField("forward-bind-port").getText()),
                "a refusal must keep what was typed");

        // Closing the window leaves the port open.
        pressPort("forwards-close");
        assertTrue(get(() -> Focus.isInside(terminal().view())));
        try (var _ = new Socket(InetAddress.getLoopbackAddress(), port)) {
            run(() -> input.send(terminal().view(),
                    new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.G, true, true, false, false)));
        }
        run(() -> button(portRows().getFirst(), "Chiudi").fire());
        await("the port is still listed", () -> portRows().isEmpty());

        // The ports are in a window of their own, so opening the files leaves them where they are.
        openFiles();
        assertNotNull(get(() -> forwardsRoot().lookup("#forwards-start")), "the ports must stay open");
        assertNotNull(get(() -> terminal().lookup("#files-table")), "the files must be open too");
        run(() -> terminal().toggleForwards(tools));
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
        return get(() -> ((Label) forwardsRoot().lookup("#forwards-message")).getText());
    }

    /** The ports are in a window of their own. Call it on the JavaFX thread. */
    private ForwardsPane forwardsRoot() {
        var root = Window.getWindows().stream()
                .map(Window::getScene)
                .filter(scene -> scene != null && scene.getRoot() instanceof ForwardsPane)
                .map(scene -> (ForwardsPane) scene.getRoot())
                .findFirst().orElseThrow(() -> new AssertionError("the window of the ports is not open"));
        root.applyCss();
        root.layout();
        return root;
    }


    private TextField portField(String id) {
        return (TextField) forwardsRoot().lookup("#" + id);
    }

    private void pressPort(String id) throws Exception {
        run(() -> ((Button) forwardsRoot().lookup("#" + id)).fire());
    }

    /** The rows are in a scroll pane, whose contents exist only after a layout. */
    private List<Node> portRows() {
        return List.copyOf(forwardsRoot().lookupAll(".transfer-row"));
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
                other.setFileTools(tools);
                other.newTab();
                var only = other.workspace().selectedTab().orElseThrow().focused();
                assertTrue(other.paneMenu(only).getItems().getFirst().isDisable());
                assertTrue(other.paneMenu(only).getItems().get(1).isDisable());
                other.frame(only).terminal().toggleFiles(tools);
                other.frame(only).terminal().toggleForwards(tools);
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
        openFiles("documenti", "leggimi");
    }

    private void openFiles(String... expected) throws Exception {
        run(() -> {
            var item = view.paneMenu(pane).getItems().getFirst();
            assertFalse(item.isDisable());
            item.fire();
        });
        awaitNames(expected);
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
    private FileTable<app.tessilla.files.RemoteFile> table() {
        return (FileTable<app.tessilla.files.RemoteFile>) terminal().lookup("#files-table");
    }

    private String message() {
        return ((Label) terminal().lookup("#files-message")).getText();
    }

    private List<String> names() {
        return get(() -> table() == null ? List.<String>of()
                : table().files().stream().map(app.tessilla.files.RemoteFile::name).toList());
    }

    private void awaitNames(String... expected) throws Exception {
        assertTrue(Fx.waitUntil(() -> names().equals(List.of(expected)), 10_000),
                () -> "files: " + names() + ", message: " + get(this::message));
    }

    private void select(String name) throws Exception {
        run(() -> {
            table().getSelectionModel().clearSelection();
            table().getSelectionModel().select(table().files().stream()
                    .filter(file -> file.name().equals(name)).findFirst().map(FileTable.Entry::new).orElseThrow());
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

    /** By the text of the button, or by what it says for the icons that have no text. */
    private static Button button(Node parent, String text) {
        return parent.lookupAll(".button").stream().map(Button.class::cast)
                .filter(button -> text.equals(button.getText()) || text.equals(button.getAccessibleText()))
                .findFirst().orElseThrow();
    }

    /** The icon is shown only when the transfer has ended, in place of the button that cancels. */
    private static Button removeButton(TransferRow row) {
        var remove = (Button) row.lookup("#transfer-remove");
        assertTrue(remove.isVisible());
        assertEquals("", remove.getText());
        assertEquals(remove.getAccessibleText(), remove.getTooltip().getText());
        assertEquals(row.transfer().progress().canResume() ? "Togli dall'elenco ed elimina i file incompleti"
                : "Togli dall'elenco", remove.getAccessibleText());
        assertFalse(button(row, "Annulla").isVisible());
        return remove;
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
}
