package app.tessilla.ui;

import app.tessilla.files.BatchRename;
import app.tessilla.files.Destinations;
import app.tessilla.files.FileNames;
import app.tessilla.files.FileSource;
import app.tessilla.files.FilesException;
import app.tessilla.files.LocalFile;
import app.tessilla.files.OperationLog;
import app.tessilla.files.OperationLog.Outcome;
import app.tessilla.files.RemoteFile;
import app.tessilla.files.RemoteFiles;
import app.tessilla.files.ServerCommands;
import app.tessilla.files.ServerJob;
import app.tessilla.files.TransferQueue;
import javafx.application.Platform;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyCombination.Modifier;
import javafx.scene.input.KeyEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static app.tessilla.i18n.Texts.tr;
import static javafx.scene.input.KeyCombination.ALT_DOWN;
import static javafx.scene.input.KeyCombination.CONTROL_DOWN;
import static javafx.scene.input.KeyCombination.SHIFT_DOWN;

/**
 * What can be done with the selected remote files, besides the basic operations of their pane. What
 * takes time has its own channels and a row to cancel it. Use on the JavaFX thread only.
 */
final class FileActions {

    private static final Logger LOG = LoggerFactory.getLogger(FileActions.class);
    private static final int MAX_COMPARED_BYTES = 10 * 1024 * 1024;
    /** They are kept in memory until they are printed. */
    private static final int MAX_PRINTED_BYTES = 50 * 1024 * 1024;

    private interface Work<T> {
        T run(ServerJob job) throws IOException;
    }

    private final FilesPane pane;
    private final FileTable<RemoteFile> table;
    private final FileSource source;
    private final FileTools tools;
    private final FileDialogs dialogs;
    private final OperationLog log;
    private final String host;
    private final Predicate<String> onInsert;
    private final Set<ServerJob> running = new HashSet<>();
    private final Map<MenuItem, Predicate<List<RemoteFile>>> conditions = new LinkedHashMap<>();
    private final Map<KeyCombination, Runnable> keys = new LinkedHashMap<>();

    /**
     * @param host     key of the kind of session, for its web site
     * @param onInsert types a text in the terminal, and returns whether it was possible
     */
    FileActions(FilesPane pane, FileTable<RemoteFile> table, FileSource source, FileTools tools, OperationLog log,
                String host, Predicate<String> onInsert) {
        this.pane = pane;
        this.table = table;
        this.source = source;
        this.tools = tools;
        this.dialogs = tools.dialogs();
        this.log = log;
        this.host = host;
        this.onInsert = onInsert;
    }

    boolean isBusy() {
        return !running.isEmpty();
    }

    /** Stops everything, without waiting for the server. */
    void close() {
        for (var job : running) {
            Thread.ofVirtual().start(job::cancel);
        }
        running.clear();
    }

    // --- Menu and keys ---

    MenuItem duplicateItem() {
        return item(tr("fileActions.duplicateMenu"), "files-menu-duplicate", this::duplicate,
                files -> !files.isEmpty(), KeyCode.F5, SHIFT_DOWN);
    }

    MenuItem moveItem() {
        return item(tr("fileActions.moveMenu"), "files-menu-move", this::move, files -> !files.isEmpty(),
                KeyCode.F6, SHIFT_DOWN);
    }

    MenuItem copyItem() {
        return item(tr("fileActions.copyMenu"), "files-menu-copy", this::copyFiles, files -> !files.isEmpty(),
                KeyCode.C, CONTROL_DOWN);
    }

    MenuItem pasteItem() {
        return item(tr("fileActions.pasteMenu"), "files-menu-paste", this::paste, _ -> !ClipboardFiles.get().isEmpty(),
                KeyCode.V, CONTROL_DOWN);
    }

    Menu commandsMenu() {
        Predicate<List<RemoteFile>> some = files -> !files.isEmpty();
        var menu = new Menu(tr("fileActions.commandsMenu"));
        menu.setId("files-menu-commands");
        menu.getItems().addAll(
                item(tr("fileActions.touchMenu"), "files-menu-touch", this::touch, some),
                item(tr("fileActions.compressMenu"), "files-menu-compress", this::compress, some),
                item(tr("fileActions.extractMenu"), "files-menu-extract", this::extract,
                        FileActions::allRegular),
                item(tr("fileActions.searchMenu"), "files-menu-search", this::search, some),
                item(tr("fileActions.printMenu"), "files-menu-print", this::print, FileActions::allRegular),
                new SeparatorMenuItem(),
                item(tr("fileActions.compareMenu"), "files-menu-compare", this::compare,
                        _ -> pair().isPresent(), KeyCode.C, CONTROL_DOWN, ALT_DOWN, SHIFT_DOWN),
                item(tr("fileActions.checksumMenu"), "files-menu-checksum", this::verifyChecksum,
                        _ -> pair().isPresent()),
                item(tr("fileActions.renameMenu"), "files-menu-rename-all", this::renameAll, some),
                item(tr("fileActions.webUrlsMenu"), "files-menu-http", this::showWebUrls, some));
        return menu;
    }

    Menu namesMenu() {
        Predicate<List<RemoteFile>> some = files -> !files.isEmpty();
        var menu = new Menu(tr("fileActions.namesMenu"));
        menu.setId("files-menu-names");
        menu.getItems().addAll(
                item(tr("fileActions.insertMenu"), "files-menu-insert", this::insertPaths, some,
                        KeyCode.ENTER, CONTROL_DOWN),
                item(tr("fileActions.copyNamesMenu"), "files-menu-copy-names", this::copyNames, some,
                        KeyCode.C, CONTROL_DOWN, SHIFT_DOWN),
                item(tr("fileActions.copyPathsMenu"), "files-menu-copy-paths", this::copyPaths, some,
                        KeyCode.C, CONTROL_DOWN, ALT_DOWN),
                item(tr("fileActions.urlsMenu"), "files-menu-urls", this::showUrls,
                        files -> !files.isEmpty() && !source.url().isEmpty()));
        return menu;
    }

    /** Forgets the items of the last menu. */
    void clearMenu() {
        conditions.clear();
    }

    /** Enables only what can be done with the selected files. */
    void updateMenu() {
        var selected = table.selected();
        conditions.forEach((item, condition) -> item.setDisable(!condition.test(selected)));
    }

    /** The menu shows these keys, but they only work when the list has the keyboard. */
    void installKeys() {
        table.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            for (var entry : keys.entrySet()) {
                if (entry.getKey().match(event)) {
                    event.consume();
                    entry.getValue().run();
                    return;
                }
            }
        });
    }

    private MenuItem item(String text, String id, Runnable action, Predicate<List<RemoteFile>> condition,
                          KeyCode code, Modifier... modifiers) {
        var item = item(text, id, action, condition);
        var key = new KeyCodeCombination(code, modifiers);
        item.setAccelerator(key);
        keys.put(key, action);
        return item;
    }

    private MenuItem item(String text, String id, Runnable action, Predicate<List<RemoteFile>> condition) {
        var item = new MenuItem(text);
        item.setId(id);
        item.setOnAction(_ -> action.run());
        conditions.put(item, condition);
        return item;
    }

    private static boolean allRegular(List<RemoteFile> files) {
        return !files.isEmpty() && files.stream().allMatch(RemoteFile::regular);
    }

    // --- Copies ---

    private void duplicate() {
        var chosen = table.selected();
        if (chosen.isEmpty()) {
            return;
        }
        var folder = pane.folder();
        var initial = chosen.size() > 1 ? withSlash(folder) : RemoteFiles.join(folder,
                Destinations.copyName(chosen.getFirst().name(), pane.names()));
        askDestination(tr("fileActions.duplicateTitle"), initial).ifPresent(typed ->
                run(tr("fileActions.duplicate"), chosen, job -> {
                    var plan = job.withFiles(remote -> Destinations.find(remote, chosen, folder, typed));
                    return job.withShell(chosen.getFirst().path(), shell -> {
                        for (var entry : plan.entrySet()) {
                            ServerCommands.duplicate(shell, entry.getKey(), entry.getValue());
                        }
                        return List.copyOf(plan.values());
                    });
                }, targets -> pane.refresh(targets.size() > 1 ? "" : nameIn(targets.getFirst(), pane.folder()))));
    }

    private void move() {
        var chosen = table.selected();
        if (chosen.isEmpty()) {
            return;
        }
        var folder = pane.folder();
        var initial = chosen.size() > 1 ? withSlash(folder) : chosen.getFirst().path();
        askDestination(tr("fileActions.moveTitle"), initial).filter(typed -> !typed.equals(initial)).ifPresent(typed ->
                run(tr("fileActions.move"), chosen, job -> job.withFiles(remote -> {
                    var plan = Destinations.find(remote, chosen, folder, typed);
                    for (var entry : plan.entrySet()) {
                        remote.move(entry.getKey(), entry.getValue());
                    }
                    return true;
                }), _ -> pane.refresh("")));
    }

    private Optional<String> askDestination(String title, String initial) {
        return dialogs.askText(title, tr("fileActions.destinationHelp"), initial);
    }

    private static String withSlash(String folder) {
        return folder.endsWith("/") ? folder : folder + "/";
    }

    /** The name of a file if it is in a folder, or an empty string. */
    private static String nameIn(String path, String folder) {
        return RemoteFiles.parentOf(path).equals(folder) ? path.substring(path.lastIndexOf('/') + 1) : "";
    }

    /** Other programs need real files, so they are downloaded first, in a private folder. */
    private void copyFiles() {
        var chosen = table.selected();
        if (chosen.isEmpty()) {
            return;
        }
        Path folder;
        try {
            folder = tools.scratch().create();
        } catch (IOException e) {
            LOG.debug("No folder for the clipboard", e);
            pane.showProblem(tr("fileActions.noScratch", e.getMessage()));
            return;
        }
        pane.download(chosen, folder, row -> {
            var files = chosen.stream().map(file -> folder.resolve(file.name()))
                    .filter(file -> Files.exists(file, LinkOption.NOFOLLOW_LINKS)).toList();
            if (files.isEmpty()) {
                row.addNote(tr("fileActions.nothingToPaste"));
            } else {
                ClipboardFiles.put(files);
                row.addNote(tr("fileActions.canPaste"));
            }
        });
    }

    private void paste() {
        pane.upload(ClipboardFiles.get());
    }

    // --- Commands ---

    private void touch() {
        var chosen = table.selected();
        runShell(tr("fileActions.touch"), chosen, shell -> {
            ServerCommands.touch(shell, chosen);
            return true;
        }, _ -> pane.refresh(""));
    }

    private void compress() {
        var chosen = table.selected();
        if (chosen.isEmpty()) {
            return;
        }
        var folder = pane.folder();
        var name = chosen.size() == 1 ? chosen.getFirst().name() + ".tar.gz" : tr("fileActions.archiveName");
        dialogs.askText(tr("fileActions.compressTitle"), tr("fileActions.compressHelp"),
                RemoteFiles.join(folder, name)).ifPresent(typed -> {
                    var target = absolute(folder, typed);
                    runShell(tr("fileActions.compress"), chosen, shell -> {
                        ServerCommands.compress(shell, folder, names(chosen), target);
                        return true;
                    }, _ -> pane.refresh(nameIn(target, pane.folder())));
                });
    }

    private void extract() {
        var chosen = table.selected();
        if (!allRegular(chosen)) {
            return;
        }
        var folder = pane.folder();
        dialogs.askText(tr("fileActions.extractTitle"), tr("fileActions.extractHelp"),
                withSlash(folder)).ifPresent(typed -> {
                    var target = absolute(folder, typed);
                    runShell(tr("fileActions.extract"), chosen, shell -> {
                        boolean kept = false;
                        for (var archive : chosen) {
                            kept |= ServerCommands.extract(shell, archive, target);
                        }
                        return kept;
                    }, kept -> {
                        pane.refresh("");
                        if (kept) {
                            pane.showProblem(tr("fileActions.extractKept"));
                        }
                    });
                });
    }

    private void search() {
        var chosen = table.selected();
        if (chosen.isEmpty()) {
            return;
        }
        var folder = pane.folder();
        dialogs.askText(tr("fileActions.searchTitle"), tr("fileActions.searchHelp"), "").ifPresent(expression ->
                runShell(tr("fileActions.search"), chosen,
                        shell -> ServerCommands.search(shell, folder, names(chosen), expression),
                        found -> showResult(found.truncated() ? tr("fileActions.someResults", expression)
                                : tr("fileActions.results", expression),
                                found.text().isEmpty() ? tr("fileActions.noResults") : found.text())));
    }

    private void print() {
        var chosen = table.selected();
        if (!allRegular(chosen)) {
            return;
        }
        long size = chosen.stream().mapToLong(RemoteFile::size).sum();
        if (size > MAX_PRINTED_BYTES) {
            pane.showProblem(tr("fileActions.printLimit", TransferRow.size(MAX_PRINTED_BYTES)));
            return;
        }
        run(tr("fileActions.findPrinters"), chosen, _ -> tools.programs().printers(), printers ->
                dialogs.askPrinter(tr("fileActions.confirmPrint", TransferQueue.describe(names(chosen))), printers)
                        .ifPresent(printer -> run(tr("fileActions.print"), chosen, job -> {
                            // All of them first, so a problem does not leave only a part printed.
                            var contents = new LinkedHashMap<RemoteFile, byte[]>();
                            job.withFiles(remote -> {
                                int left = MAX_PRINTED_BYTES;
                                for (var file : chosen) {
                                    var bytes = read(remote, file, left);
                                    left -= bytes.length;
                                    contents.put(file, bytes);
                                }
                                return true;
                            });
                            for (var entry : contents.entrySet()) {
                                if (job.isCancelled()) {
                                    throw new FilesException(tr("fileActions.cancelled"));
                                }
                                tools.programs().print(printer, entry.getKey().name(), entry.getValue());
                            }
                            return true;
                        }, _ -> dialogs.showText(tr("fileActions.print"), tr("fileActions.printed", printer,
                                TransferQueue.describe(names(chosen)))))));
    }

    private void renameAll() {
        var chosen = table.selected();
        if (chosen.isEmpty()) {
            return;
        }
        dialogs.askRenames(names(chosen), pane.names()).ifPresent(rule -> {
            var changes = rule.preview(names(chosen), pane.names());
            if (changes.stream().anyMatch(change -> !change.problem().isEmpty())) {
                pane.showProblem(tr("fileActions.namesChanged"));
                return;
            }
            run(tr("fileActions.rename"), chosen, job -> job.withFiles(remote -> {
                for (int i = 0; i < chosen.size(); i++) {
                    if (changes.get(i).changes()) {
                        remote.rename(chosen.get(i), changes.get(i).after());
                    }
                }
                return true;
            }), _ -> pane.refresh(""));
        });
    }

    // --- A remote file and a local one ---

    private record Pair(RemoteFile remote, LocalFile local) {
    }

    /** One file selected on each side, or empty. */
    private Optional<Pair> pair() {
        if (!pane.isWide()) {
            return Optional.empty();
        }
        return table.selectedOne().filter(RemoteFile::regular).flatMap(remote ->
                pane.local().table().selectedOne().filter(LocalFile::regular).map(local -> new Pair(remote, local)));
    }

    private Optional<Pair> needPair() {
        var found = pair();
        if (found.isEmpty()) {
            pane.showProblem(tr("fileActions.needPair"));
        }
        return found;
    }

    private void compare() {
        needPair().ifPresent(pair -> run(tr("fileActions.compare"), List.of(pair.remote()), job -> {
            if (Files.size(pair.local().path()) > MAX_COMPARED_BYTES) {
                throw tooLarge(MAX_COMPARED_BYTES);
            }
            var contents = job.withFiles(remote -> read(remote, pair.remote(), MAX_COMPARED_BYTES));
            return tools.programs().compare(pair.remote().path() + " (server)", contents, pair.local().path());
        }, differences -> showResult(tr("fileActions.differences"),
                differences.orElse(tr("fileActions.same")))));
    }

    private void verifyChecksum() {
        needPair().ifPresent(pair -> runShell(tr("fileActions.checksum"), List.of(pair.remote()), shell ->
                List.of(ServerCommands.checksum(shell, pair.remote()), checksum(pair.local().path())), sums ->
                dialogs.showText(sums.getFirst().equals(sums.getLast())
                        ? tr("fileActions.same") : tr("fileActions.different"),
                        "SHA-256\n\n" + pair.remote().path() + " (server)\n" + sums.getFirst() + "\n\n"
                                + pair.local().path() + "\n" + sums.getLast())));
    }

    private static String checksum(Path file) throws IOException {
        try (var input = new DigestInputStream(Files.newInputStream(file), MessageDigest.getInstance("SHA-256"))) {
            input.transferTo(java.io.OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(input.getMessageDigest().digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] read(RemoteFiles remote, RemoteFile file, int limit) throws IOException {
        if (file.size() > limit) {
            throw tooLarge(limit);
        }
        try (var input = remote.read(file.path())) {
            var bytes = input.readNBytes(limit);
            // Some protocols can only use the channel again after the end was read.
            if (input.read() >= 0) {
                throw tooLarge(limit);
            }
            return bytes;
        }
    }

    private static FilesException tooLarge(int limit) {
        return new FilesException(tr("fileActions.tooLarge", TransferRow.size(limit)));
    }

    // --- Names ---

    private void insertPaths() {
        withNames(() -> {
            // Full paths, because the terminal can be in another folder. The user decides when to run them.
            if (!onInsert.test(FileNames.forShell(paths(table.selected())) + " ")) {
                pane.showProblem(tr("fileActions.cannotInsert"));
            }
        });
    }

    void copyNames() {
        withNames(() -> ClipboardFiles.put(FileNames.lines(names(table.selected()))));
    }

    private void copyPaths() {
        withNames(() -> ClipboardFiles.put(FileNames.lines(paths(table.selected()))));
    }

    private void showUrls() {
        dialogs.showText(tr("fileActions.urlsTitle"), table.selected().stream()
                .map(file -> source.url() + FileNames.encodePath(file.path()) + (file.folder() ? "/" : ""))
                .collect(Collectors.joining("\n")));
    }

    private void showWebUrls() {
        var chosen = table.selected();
        try {
            dialogs.askWebSite(tools.places().site(host)).ifPresent(site -> {
                try {
                    var urls = new StringBuilder();
                    for (var file : chosen) {
                        urls.append(urls.isEmpty() ? "" : "\n").append(site.url(file));
                    }
                    Thread.ofVirtual().name("places").start(() -> {
                        try {
                            tools.places().setSite(host, site);
                        } catch (IOException e) {
                            LOG.debug("Could not remember the web site", e);
                        }
                    });
                    dialogs.showText(tr("fileActions.webUrlsTitle"), urls.toString());
                } catch (FilesException e) {
                    pane.showProblem(e.getMessage());
                }
            });
        } catch (IOException e) {
            pane.showProblem(e.getMessage());
        }
    }

    private interface NamesAction {
        void run() throws FilesException;
    }

    private void withNames(NamesAction action) {
        if (table.selected().isEmpty()) {
            return;
        }
        pane.showProblem("");
        try {
            action.run();
        } catch (FilesException e) {
            pane.showProblem(e.getMessage());
        }
    }

    private static List<String> names(List<RemoteFile> files) {
        return files.stream().map(RemoteFile::name).toList();
    }

    private static List<String> paths(List<RemoteFile> files) {
        return files.stream().map(RemoteFile::path).toList();
    }

    private static String absolute(String folder, String typed) {
        var path = typed.startsWith("/") ? typed : RemoteFiles.join(folder, typed);
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return path;
    }

    // --- Running ---

    private void showResult(String title, String text) {
        if (pane.showsLists()) {
            pane.showPage(new TextPage(RemoteFile.visible(title), text, pane::showLists));
        } else {
            pane.showProblem(tr("fileActions.otherPage"));
        }
    }

    private <T> void runShell(String action, List<RemoteFile> files,
                              ServerJob.Work<app.tessilla.files.ServerShell, T> work, Consumer<T> onDone) {
        if (!files.isEmpty()) {
            run(action, files, job -> job.withShell(files.getFirst().path(), work), onDone);
        }
    }

    /** Runs something on another thread, with a row to cancel it. */
    private <T> void run(String action, List<RemoteFile> files, Work<T> work, Consumer<T> onDone) {
        pane.showProblem("");
        var job = new ServerJob(source);
        var row = new TaskRow[1];
        row[0] = new TaskRow(action + ": " + TransferQueue.describe(names(files)), tr("fileActions.running"), () -> {
            end(job, row[0]);
            Thread.ofVirtual().start(() -> {
                job.cancel();
                // A part may have been done.
                Platform.runLater(() -> pane.refresh(""));
            });
        });
        running.add(job);
        pane.addRow(row[0]);
        var operation = log.start(action, files.size() == 1 ? files.getFirst().path()
                : tr("fileActions.items", pane.folder(), files.size()));
        Thread.ofVirtual().name("file-command").start(() -> {
            try {
                var result = work.run(job);
                operation.end(Outcome.DONE, "");
                pane.answer(() -> {
                    if (end(job, row[0])) {
                        onDone.accept(result);
                    }
                });
            } catch (IOException | RuntimeException e) {
                LOG.debug("File command failed", e);
                var problem = e.getMessage() == null ? tr("fileActions.failed") : e.getMessage();
                operation.end(job.isCancelled() ? Outcome.STOPPED : Outcome.FAILED,
                        job.isCancelled() ? tr("fileActions.cancelled") : problem);
                pane.answer(() -> {
                    if (end(job, row[0])) {
                        // A part may have been done. Asking for the list also clears the last problem.
                        pane.refresh("");
                        pane.showProblem(problem);
                    }
                });
            }
        });
    }

    /** Returns false if it had already ended, for example because it was cancelled. */
    private boolean end(ServerJob job, TaskRow row) {
        pane.removeRow(row);
        return running.remove(job);
    }
}
