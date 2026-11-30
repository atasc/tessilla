package app.tessera.ui;

import app.tessera.files.FileEntry;
import app.tessera.files.FileSource;
import app.tessera.files.LocalFile;
import app.tessera.files.RemoteFile;
import app.tessera.files.RemoteFiles;
import app.tessera.files.Transfer;
import app.tessera.files.Transfer.Conflict;
import app.tessera.files.TransferQueue;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ObservableBooleanValue;
import javafx.beans.value.ObservableValue;
import javafx.css.PseudoClass;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextField;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DataFormat;
import javafx.scene.input.DragEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Shows the files of a remote host and transfers them. It can also show the local files beside them,
 * which needs more space. Everything that waits for the server runs
 * on another thread. Use on the JavaFX thread only.
 */
final class FilesPane extends VBox implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(FilesPane.class);
    private static final PseudoClass DROP_TARGET = PseudoClass.getPseudoClass("drop-target");
    private static final Duration UPDATE_INTERVAL = Duration.millis(250);
    private static final int MAX_NAMES_SHOWN = 5;
    /** Marks remote files dragged inside the pane. Only their table knows which ones they are. */
    private static final DataFormat REMOTE_FILES = new DataFormat("application/x-tessera-remote-files");

    private interface Request<T> {
        T run(RemoteFiles remote) throws IOException;
    }

    private record Listing(String folder, List<RemoteFile> files) {
    }

    private final FileSource source;
    private final FileDialogs dialogs;
    private final TransferQueue transfers;
    /** One thread, so the requests share a channel and run in order. */
    private final ExecutorService requests =
            Executors.newSingleThreadExecutor(Thread.ofVirtual().name("files").factory());
    private final Timeline updates = new Timeline(new KeyFrame(UPDATE_INTERVAL, _ -> updateTransfers()));

    private final TextField path = new TextField();
    private final TextField filter = new TextField();
    private final FileTable<RemoteFile> table = new FileTable<>(this::activate);
    private final VBox remoteSide = new VBox(6);
    private final BooleanProperty wide = new SimpleBooleanProperty();
    private final BooleanProperty remoteReady = new SimpleBooleanProperty();
    private final Label placeholder = new Label();
    private final Label message = new Label();
    private final VBox rows = new VBox();

    /** Null until it is needed. */
    private LocalFilesPane local;
    private SplitPane sides;
    private List<RemoteFile> files = List.of();
    private String folder = "";
    /** Number of the last folder asked for. Older answers are ignored. */
    private int lastListing;
    private boolean closed;

    /** Used by the request thread. Volatile because {@link #close} uses it too. */
    private volatile RemoteFiles channel;
    private volatile boolean channelClosed;

    /**
     * @param terminalFolder folder reported by the shell, possibly as a URL, or an empty string
     * @param onWide         asks for more space, or for less; the answer is {@link #setWide}
     */
    FilesPane(FileSource source, FileDialogs dialogs, ObservableValue<String> terminalFolder,
              Consumer<Boolean> onWide, Runnable onClose) {
        this.source = source;
        this.dialogs = dialogs;
        transfers = new TransferQueue(source);

        path.setId("files-path");
        path.setAccessibleText("Cartella remota");
        path.setOnAction(_ -> open(path.getText().strip()));
        HBox.setHgrow(path, Priority.ALWAYS);
        filter.setId("files-filter");
        filter.setPromptText("Filtra");
        filter.textProperty().subscribe((_, _) -> showFiles());

        var here = button("Cartella del terminale", "files-here",
                () -> terminalPath(terminalFolder.getValue()).ifPresent(this::open));
        here.disableProperty().bind(terminalFolder.map(text -> terminalPath(text).isEmpty()).orElse(true));
        var navigation = new HBox(6, button("Su", "files-up", this::goUp), path,
                button("Aggiorna", "files-refresh", this::refresh), button("×", "files-close", onClose));
        var nothingSelected = Bindings.isEmpty(table.getSelectionModel().getSelectedItems());
        var download = button("Scarica…", "files-download", this::download);
        download.disableProperty().bind(nothingSelected);
        var copy = button("← Scarica", "files-copy", this::downloadHere);
        copy.disableProperty().bind(nothingSelected);
        var upload = button("Carica file…", "files-upload", () -> upload(dialogs.chooseFiles()));
        var uploadFolder = button("Carica cartella…", "files-upload-folder", () ->
                upload(dialogs.chooseFolder("Cartella da caricare").stream().toList()));
        // With the local files, there is no need to choose them in another window.
        showWhen(copy, wide);
        List.of(download, upload, uploadFolder).forEach(button -> showWhen(button, wide.not()));
        var layout = button("", "files-wide", () -> onWide.accept(!wide.get()));
        layout.textProperty().bind(wide.map(now -> now ? "Mostra il terminale" : "Due pannelli"));
        var actions = new FlowPane(6, 6, copy, here, download,
                button("Nuova cartella", "files-new-folder", this::makeFolder), upload, uploadFolder, layout);

        createTable();
        VBox.setVgrow(table, Priority.ALWAYS);

        message.setId("files-message");
        message.setWrapText(true);
        message.setMinHeight(USE_PREF_SIZE);
        message.managedProperty().bind(message.textProperty().isNotEmpty());
        var transferList = new ScrollPane(rows);
        transferList.setFitToWidth(true);
        transferList.setMaxHeight(190);
        transferList.setMinHeight(0);
        var hasTransfers = Bindings.isNotEmpty(rows.getChildren());
        transferList.visibleProperty().bind(hasTransfers);
        transferList.managedProperty().bind(hasTransfers);

        var title = new Label("Server");
        title.getStyleClass().add("side-title");
        showWhen(title, wide);
        remoteSide.getChildren().addAll(title, navigation, actions, filter, table);
        remoteSide.getStyleClass().add("files-side");
        remoteSide.setMinWidth(0);
        VBox.setVgrow(remoteSide, Priority.ALWAYS);
        getChildren().addAll(remoteSide, message, transferList);
        getStyleClass().add("files-pane");
        setMinWidth(0);
        installDrop();
        updates.setCycleCount(Animation.INDEFINITE);
        open("");
    }

    boolean isWide() {
        return wide.get();
    }

    /** Shows or hides the local files. Both lists stay as they are. */
    void setWide(boolean newWide) {
        if (wide.get() == newWide) {
            return;
        }
        wide.set(newWide);
        table.setDetailed(newWide);
        if (newWide) {
            if (local == null) {
                createLocal();
            }
            getChildren().remove(remoteSide);
            sides.getItems().setAll(local, remoteSide);
            sides.setDividerPositions(0.5);
            getChildren().addFirst(sides);
        } else {
            sides.getItems().clear();
            getChildren().remove(sides);
            getChildren().addFirst(remoteSide);
        }
    }

    private void createLocal() {
        local = new LocalFilesPane(Path.of(System.getProperty("user.home")), dialogs, this::uploadSelected,
                message::setText);
        local.remoteReadyProperty().bind(remoteReady);
        local.acceptDrops(DROP_TARGET, event -> event.getGestureSource() == table
                && event.getDragboard().hasContent(REMOTE_FILES), this::downloadHere);
        installKeys(local.table(), table, new Keys(
                () -> local.table().selectedOne().ifPresent(local::activate), local::goUp, local::delete,
                local::rename, local::refresh, this::uploadSelected));
        sides = new SplitPane();
        VBox.setVgrow(sides, Priority.ALWAYS);
    }

    /** The local files, or null if they were never shown. */
    LocalFilesPane local() {
        return local;
    }

    void focusFiles() {
        // The split pane puts its contents in the scene only when its style is applied.
        applyCss();
        table.requestFocus();
    }

    private static void showWhen(Node node, ObservableBooleanValue condition) {
        node.visibleProperty().bind(condition);
        node.managedProperty().bind(condition);
    }

    /** Whether some transfer would be interrupted by closing the pane. */
    boolean isBusy() {
        return transfers.isBusy();
    }

    /** Cancels the transfers and closes the channels, without waiting for the server. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        updates.stop();
        transfers.close();
        if (local != null) {
            local.close();
        }
        channelClosed = true;
        var open = channel;
        requests.shutdown();
        if (open != null) {
            Thread.ofVirtual().start(() -> closeQuietly(open));
        }
    }

    // --- Browsing ---

    /** Opens a folder, or the initial one if the path is empty. */
    private void open(String target) {
        int number = ++lastListing;
        placeholder.setText("Caricamento…");
        request(remote -> {
            var resolved = target.isEmpty() ? remote.home() : remote.resolve(target);
            return new Listing(resolved, remote.list(resolved));
        }, listing -> {
            if (number != lastListing) {
                return;
            }
            if (!listing.folder().equals(folder)) {
                filter.clear();
            }
            folder = listing.folder();
            remoteReady.set(true);
            files = listing.files();
            path.setText(folder);
            showFiles();
        }, problem -> {
            if (number == lastListing) {
                // Stay in the current folder.
                path.setText(folder);
                placeholder.setText("");
                message.setText(problem);
            }
        });
    }

    private void refresh() {
        open(folder);
    }

    private void goUp() {
        if (!folder.isEmpty()) {
            open(RemoteFiles.parentOf(folder));
        }
    }

    private void showFiles() {
        var text = filter.getText().strip().toLowerCase(Locale.ROOT);
        table.show(files.stream()
                .filter(file -> file.name().toLowerCase(Locale.ROOT).contains(text))
                .toList());
        placeholder.setText(files.isEmpty() ? "La cartella è vuota" : "Nessun file corrisponde al filtro");
    }

    private void createTable() {
        table.setId("files-table");
        table.setPlaceholder(placeholder);
        table.setContextMenu(createMenu());
        installKeys(table, null, new Keys(() -> table.selectedOne().ifPresent(this::activate), this::goUp,
                this::delete, this::rename, this::refresh, this::downloadHere));
        table.setOnDragDetected(event -> {
            if (wide.get() && !table.selected().isEmpty()) {
                var content = new ClipboardContent();
                content.put(REMOTE_FILES, "");
                table.startDragAndDrop(TransferMode.COPY).setContent(content);
                event.consume();
            }
        });
    }

    /** What the keys do in a list. */
    private record Keys(Runnable open, Runnable up, Runnable delete, Runnable rename, Runnable refresh,
                        Runnable copy) {
    }

    /** @param other list that Tab goes to, or null for the local one */
    private void installKeys(FileTable<?> list, FileTable<?> other, Keys keys) {
        // A filter, because otherwise the list would use some of these keys itself.
        list.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.isAltDown() || event.isShiftDown() || event.isMetaDown()) {
                return;
            }
            if (event.isControlDown()) {
                if (event.getCode() == KeyCode.R) {
                    keys.refresh().run();
                    event.consume();
                }
                return;
            }
            switch (event.getCode()) {
                case ENTER -> keys.open().run();
                case BACK_SPACE -> keys.up().run();
                case DELETE -> keys.delete().run();
                case F2 -> keys.rename().run();
                case F5 -> (wide.get() ? keys.copy() : keys.refresh()).run();
                case TAB -> {
                    if (!wide.get()) {
                        return;
                    }
                    (other == null ? local.table() : other).requestFocus();
                }
                default -> {
                    return;
                }
            }
            event.consume();
        });
    }

    private ContextMenu createMenu() {
        var open = item("Apri cartella", "files-menu-open", () -> table.selectedOne().ifPresent(this::activate));
        var download = item("Scarica", "files-menu-download", () -> {
            if (wide.get()) {
                downloadHere();
            } else {
                download();
            }
        });
        var rename = item("Rinomina…", "files-menu-rename", this::rename);
        var delete = item("Elimina…", "files-menu-delete", this::delete);
        var menu = new ContextMenu(open, download, rename, delete);
        menu.setOnShowing(_ -> {
            var one = table.selectedOne();
            open.setDisable(one.filter(RemoteFile::folder).isEmpty());
            rename.setDisable(one.isEmpty());
            download.setDisable(table.selected().isEmpty());
            delete.setDisable(table.selected().isEmpty());
        });
        return menu;
    }

    private void activate(RemoteFile file) {
        if (file.folder()) {
            open(file.path());
        } else if (!wide.get()) {
            // Beside the local files this would copy at once, which a double click should not do.
            download();
        }
    }

    // --- Changes ---

    private void makeFolder() {
        if (folder.isEmpty()) {
            return;
        }
        var parent = folder;
        dialogs.askName("Nuova cartella", "").ifPresent(name -> change(remote ->
                remote.makeFolder(RemoteFiles.join(parent, RemoteFile.checkName(name)))));
    }

    private void rename() {
        table.selectedOne().ifPresent(file -> dialogs.askName("Rinomina", file.name())
                .ifPresent(name -> change(remote -> remote.rename(file, name))));
    }

    private void delete() {
        var chosen = table.selected();
        if (chosen.isEmpty()) {
            return;
        }
        var question = deleteQuestion("Eliminare definitivamente dal server?", chosen);
        if (dialogs.confirm(question, "Elimina")) {
            change(remote -> {
                for (var file : chosen) {
                    remote.delete(file);
                }
            });
        }
    }

    static String deleteQuestion(String question, List<? extends FileEntry> chosen) {
        boolean folders = chosen.stream().anyMatch(file -> file.folder() && !file.link());
        return question + "\n\n" + names(chosen.stream().map(FileEntry::name).toList())
                + (folders ? "\n\nDelle cartelle si elimina anche tutto il contenuto." : "")
                + "\n\nNon si può annullare.";
    }

    private interface Change {
        void run(RemoteFiles remote) throws IOException;
    }

    /** Shows the folder again even after a failure, because a part of the change may have been done. */
    private void change(Change change) {
        request(remote -> {
            change.run(remote);
            return true;
        }, _ -> refresh(), problem -> {
            refresh();
            message.setText(problem);
        });
    }

    // --- Transfers ---

    private void upload(List<Path> sources) {
        var target = folder;
        if (sources.isEmpty() || target.isEmpty()) {
            return;
        }
        request(remote -> {
            var existing = new ArrayList<String>();
            for (var local : sources) {
                var name = local.getFileName().toString();
                if (remote.find(RemoteFiles.join(target, name)).isPresent()) {
                    existing.add(name);
                }
            }
            return existing;
        }, existing -> conflict(existing, "sul server").ifPresent(conflict ->
                follow(transfers.upload(sources, target, conflict))), message::setText);
    }

    private void download() {
        var chosen = table.selected();
        if (chosen.isEmpty()) {
            return;
        }
        dialogs.chooseFolder("Scarica in").ifPresent(target -> download(chosen, target));
    }

    /** Downloads the selected files into the local folder that is open. */
    private void downloadHere() {
        var chosen = table.selected();
        if (!chosen.isEmpty() && local != null && local.folder() != null) {
            download(chosen, local.folder());
        }
    }

    private void uploadSelected() {
        upload(local.table().selected().stream().map(LocalFile::path).toList());
    }

    private void download(List<RemoteFile> chosen, Path target) {
        var existing = chosen.stream().map(RemoteFile::name)
                .filter(name -> Files.exists(target.resolve(name), LinkOption.NOFOLLOW_LINKS))
                .toList();
        conflict(existing, "in " + target).ifPresent(conflict ->
                follow(transfers.download(chosen, target, conflict)));
    }

    /** Without conflicts, files created by others in the meantime are kept. */
    private Optional<Conflict> conflict(List<String> existing, String where) {
        return existing.isEmpty()
                ? Optional.of(Conflict.SKIP)
                : dialogs.askConflict("Esistono già " + where + ":\n\n" + names(existing)
                        + "\n\nLe cartelle vengono unite. La scelta vale per tutti i file già presenti.");
    }

    private void follow(Transfer transfer) {
        message.setText("");
        rows.getChildren().addFirst(new TransferRow(transfer, transfers::cancel,
                row -> rows.getChildren().remove(row)));
        updates.play();
    }

    private void updateTransfers() {
        boolean uploaded = false;
        boolean downloaded = false;
        boolean running = false;
        for (var node : rows.getChildren()) {
            var row = (TransferRow) node;
            if (row.update()) {
                uploaded |= row.transfer().direction() == Transfer.Direction.UPLOAD;
                downloaded |= row.transfer().direction() == Transfer.Direction.DOWNLOAD;
            }
            running |= !row.transfer().progress().finished();
        }
        if (uploaded) {
            refresh();
        }
        if (downloaded && local != null) {
            local.refresh();
        }
        if (!running) {
            updates.stop();
        }
    }

    private void installDrop() {
        remoteSide.addEventHandler(DragEvent.DRAG_OVER, event -> {
            if (event.getDragboard().hasFiles() && !folder.isEmpty()) {
                event.acceptTransferModes(TransferMode.COPY);
                remoteSide.pseudoClassStateChanged(DROP_TARGET, true);
            }
            event.consume();
        });
        remoteSide.addEventHandler(DragEvent.DRAG_EXITED, _ -> remoteSide.pseudoClassStateChanged(DROP_TARGET, false));
        remoteSide.addEventHandler(DragEvent.DRAG_DROPPED, event -> {
            var dropped = event.getDragboard().hasFiles()
                    ? event.getDragboard().getFiles().stream().map(File::toPath).toList()
                    : List.<Path>of();
            event.setDropCompleted(!dropped.isEmpty());
            event.consume();
            // The question about existing files must not keep the other application waiting.
            Platform.runLater(() -> dropFiles(dropped));
        });
    }

    /** Uploads files dragged from another application, or from the local files. */
    void dropFiles(List<Path> dropped) {
        upload(dropped);
    }

    // --- Helpers ---

    /** Runs a request in order, and gives its result back on the JavaFX thread. */
    private <T> void request(Request<T> request, Consumer<T> onResult, Consumer<String> onProblem) {
        message.setText("");
        try {
            requests.execute(() -> {
                try {
                    var result = request.run(channel());
                    answer(() -> onResult.accept(result));
                } catch (IOException | RuntimeException e) {
                    LOG.debug("File request failed", e);
                    var text = e.getMessage() == null ? "Operazione non riuscita" : e.getMessage();
                    answer(() -> onProblem.accept(text));
                }
            });
        } catch (RejectedExecutionException _) {
            // The pane was closed.
        }
    }

    private void answer(Runnable action) {
        Platform.runLater(() -> {
            if (!closed) {
                action.run();
            }
        });
    }

    /** Opens the channel again if a problem closed it. */
    private RemoteFiles channel() throws IOException {
        var current = channel;
        if (current == null || !current.isOpen()) {
            current = source.open();
            channel = current;
            if (channelClosed) {
                // The pane was closed while the channel was opening.
                closeQuietly(current);
            }
        }
        return current;
    }

    private static void closeQuietly(RemoteFiles channel) {
        try {
            channel.close();
        } catch (IOException e) {
            LOG.debug("Could not close the file channel", e);
        }
    }

    /** Shells report their folder as a path or as a {@code file:} URL. */
    static Optional<String> terminalPath(String reported) {
        if (reported == null || reported.isBlank()) {
            return Optional.empty();
        }
        if (reported.startsWith("/")) {
            return Optional.of(reported);
        }
        try {
            var url = URI.create(reported);
            return "file".equals(url.getScheme())
                    ? Optional.ofNullable(url.getPath()).filter(text -> text.startsWith("/"))
                    : Optional.empty();
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }

    private static String names(List<String> names) {
        var text = names.stream().limit(MAX_NAMES_SHOWN).map(RemoteFile::visible)
                .collect(Collectors.joining("\n"));
        int others = names.size() - MAX_NAMES_SHOWN;
        return others > 0 ? text + "\n… e altri " + others : text;
    }

    private static Button button(String text, String id, Runnable action) {
        var button = new Button(text);
        button.setId(id);
        button.setMinWidth(USE_PREF_SIZE);
        button.setOnAction(_ -> action.run());
        return button;
    }

    private static MenuItem item(String text, String id, Runnable action) {
        var item = new MenuItem(text);
        item.setId(id);
        item.setOnAction(_ -> action.run());
        return item;
    }
}
