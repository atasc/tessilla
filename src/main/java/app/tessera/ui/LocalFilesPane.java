package app.tessera.ui;

import app.tessera.files.FilesException;
import app.tessera.files.LocalFile;
import app.tessera.files.LocalFiles;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.css.PseudoClass;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DragEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** The files of this computer, beside the remote ones. Use on the JavaFX thread only. */
final class LocalFilesPane extends VBox implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(LocalFilesPane.class);

    private interface Request<T> {
        T run() throws FilesException;
    }

    private record Listing(Path folder, List<LocalFile> files) {
    }

    private interface Change {
        void run() throws FilesException;
    }

    private final FileDialogs dialogs;
    private final Consumer<String> onMessage;
    private final ExecutorService requests =
            Executors.newSingleThreadExecutor(Thread.ofVirtual().name("local-files").factory());
    private final TextField path = new TextField();
    private final FileTable<LocalFile> table = new FileTable<>(this::activate);
    private final Label placeholder = new Label();
    private final BooleanProperty remoteReady = new SimpleBooleanProperty();

    /** Null until the first folder is open. */
    private Path folder;
    private int lastListing;
    private boolean closed;

    /**
     * @param start     first folder
     * @param onUpload  uploads the selected files
     * @param onMessage shows a problem, or clears the last one
     */
    LocalFilesPane(Path start, FileTools tools, Runnable onUpload, Consumer<String> onMessage) {
        dialogs = tools.dialogs();
        this.onMessage = onMessage;
        path.setId("local-path");
        path.setAccessibleText("Cartella locale");
        path.setOnAction(_ -> openTyped());
        HBox.setHgrow(path, Priority.ALWAYS);
        var favorites = new PlacesButton("local-places", new PlacesButton.Store() {
            @Override
            public List<String> load() throws IOException {
                return tools.places().local();
            }

            @Override
            public void set(String folder, boolean favorite) throws IOException {
                tools.places().setLocal(folder, favorite);
            }
        }, () -> folder == null ? "" : folder.toString(), chosen -> open(Path.of(chosen)), onMessage);
        var navigation = new HBox(6, button("Su", "local-up", this::goUp), path, favorites,
                button("Home", "local-home", () -> open(home())),
                button("Aggiorna", "local-refresh", this::refresh));
        var upload = button("Carica →", "local-upload", onUpload);
        upload.disableProperty().bind(Bindings.isEmpty(table.getSelectionModel().getSelectedItems())
                .or(remoteReady.not()));
        var one = Bindings.size(table.getSelectionModel().getSelectedItems()).isEqualTo(1);
        var rename = button("Rinomina", "local-rename", this::rename);
        rename.disableProperty().bind(one.not());
        var delete = button("Elimina", "local-delete", this::delete);
        delete.disableProperty().bind(Bindings.isEmpty(table.getSelectionModel().getSelectedItems()));
        var actions = new FlowPane(6, 6, upload,
                button("Nuova cartella", "local-new-folder", this::makeFolder), rename, delete);

        table.setId("local-table");
        table.setPlaceholder(placeholder);
        table.setDetailed(true);
        VBox.setVgrow(table, Priority.ALWAYS);
        var title = new Label("Questo computer");
        title.getStyleClass().add("side-title");
        getChildren().addAll(title, navigation, actions, table);
        getStyleClass().add("files-side");
        setMinWidth(0);
        table.setOnDragDetected(event -> {
            var selected = table.selected();
            if (!selected.isEmpty()) {
                // As files, so they can also be dropped in other applications.
                var content = new ClipboardContent();
                content.putFiles(selected.stream().map(file -> file.path().toFile()).toList());
                table.startDragAndDrop(TransferMode.COPY).setContent(content);
                event.consume();
            }
        });
        open(start);
    }

    /** Accepts drags, for example of remote files. */
    void acceptDrops(PseudoClass target, Predicate<DragEvent> accepted, Runnable onDrop) {
        addEventHandler(DragEvent.DRAG_OVER, event -> {
            if (folder != null && accepted.test(event)) {
                event.acceptTransferModes(TransferMode.COPY);
                pseudoClassStateChanged(target, true);
            }
            event.consume();
        });
        addEventHandler(DragEvent.DRAG_EXITED, _ -> pseudoClassStateChanged(target, false));
        addEventHandler(DragEvent.DRAG_DROPPED, event -> {
            boolean valid = folder != null && accepted.test(event);
            event.setDropCompleted(valid);
            event.consume();
            if (valid) {
                // A question must not be asked during the drag.
                Platform.runLater(onDrop);
            }
        });
    }

    /** Whether the remote folder can receive files. */
    BooleanProperty remoteReadyProperty() {
        return remoteReady;
    }

    FileTable<LocalFile> table() {
        return table;
    }

    /** The open folder, or null if there is none. */
    Path folder() {
        return folder;
    }

    void goUp() {
        if (folder != null && folder.getParent() != null) {
            open(folder.getParent());
        }
    }

    void refresh() {
        if (folder != null) {
            open(folder);
        }
    }

    void activate(LocalFile file) {
        if (file.folder()) {
            open(file.path());
        }
    }

    void makeFolder() {
        if (folder == null) {
            return;
        }
        var parent = folder;
        dialogs.askName("Nuova cartella su questo computer", "")
                .ifPresent(name -> change(() -> LocalFiles.makeFolder(parent, name)));
    }

    void rename() {
        table.selectedOne().ifPresent(file -> dialogs.askName("Rinomina su questo computer", file.name())
                .ifPresent(name -> change(() -> LocalFiles.rename(file, name))));
    }

    void delete() {
        var chosen = table.selected();
        if (!chosen.isEmpty() && dialogs.confirm(
                FilesPane.deleteQuestion("Eliminare definitivamente da questo computer?", chosen), "Elimina")) {
            change(() -> {
                for (var file : chosen) {
                    LocalFiles.delete(file);
                }
            });
        }
    }

    private static Path home() {
        return Path.of(System.getProperty("user.home"));
    }

    private void openTyped() {
        var text = path.getText().strip();
        try {
            var typed = Path.of(text.equals("~") || text.startsWith("~/")
                    ? System.getProperty("user.home") + text.substring(1) : text);
            open(folder == null ? typed : folder.resolve(typed));
        } catch (InvalidPathException _) {
            onMessage.accept("Percorso non valido");
        }
    }

    private void open(Path target) {
        int number = ++lastListing;
        placeholder.setText("Caricamento…");
        request(() -> {
            var resolved = LocalFiles.resolve(target);
            return new Listing(resolved, LocalFiles.list(resolved));
        }, listing -> {
            if (number == lastListing) {
                folder = listing.folder();
                path.setText(folder.toString());
                placeholder.setText("La cartella è vuota");
                table.show(listing.files());
            }
        }, problem -> {
            if (number == lastListing) {
                path.setText(folder == null ? "" : folder.toString());
                placeholder.setText("");
                if (folder == null && !target.equals(home())) {
                    // The folder used last time may have been deleted.
                    open(home());
                    return;
                }
                onMessage.accept(problem);
            }
        });
    }

    /** Shows the folder again even after a failure, because a part of the change may have been done. */
    private void change(Change change) {
        onMessage.accept("");
        request(() -> {
            change.run();
            return true;
        }, _ -> refresh(), problem -> {
            refresh();
            onMessage.accept(problem);
        });
    }

    private <T> void request(Request<T> request, Consumer<T> onResult, Consumer<String> onProblem) {
        try {
            requests.execute(() -> {
                try {
                    var result = request.run();
                    answer(() -> onResult.accept(result));
                } catch (FilesException | RuntimeException e) {
                    LOG.debug("Local file request failed", e);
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

    @Override
    public void close() {
        closed = true;
        requests.shutdown();
    }

    private static Button button(String text, String id, Runnable action) {
        var button = new Button(text);
        button.setId(id);
        button.setMinWidth(USE_PREF_SIZE);
        button.setOnAction(_ -> action.run());
        return button;
    }
}
