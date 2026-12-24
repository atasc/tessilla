package app.tessilla.ui;

import app.tessilla.files.FilesException;
import app.tessilla.files.LocalFile;
import app.tessilla.files.LocalFiles;
import app.tessilla.files.OperationLog;
import app.tessilla.files.Places.Favorites;
import app.tessilla.storage.UserDirectories;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.css.PseudoClass;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DragEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static app.tessilla.i18n.Texts.tr;

/**
 * The files of this computer, beside the remote ones. Use on the JavaFX thread only.
 */
final class LocalFilesPane extends VBox implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(LocalFilesPane.class);

  /**
   * Below this width the common folders are only icons, to leave room for the names of the files.
   */
  private static final double ROOM_FOR_NAMES = 700;

  private interface Request<T> {
    T run() throws FilesException;
  }

  private record Listing(Path folder, List<LocalFile> files) {
  }

  private interface Maker {
    void make(Path parent, String name) throws FilesException;
  }

  private interface Change {
    void run() throws FilesException;
  }

  private final FileDialogs dialogs;
  private final OperationLog log;
  private final Consumer<String> onMessage;
  private final ExecutorService requests =
      Executors.newSingleThreadExecutor(Thread.ofVirtual().name("local-files").factory());
  private final TextField path = new TextField();
  private final PathSuggestions suggestions = new PathSuggestions(path,
      File.separatorChar == '/' ? "/" : File.separator + "/", this::findFolders);
  private final CommonFolders common = new CommonFolders(this::navigate);
  private final FileTable<LocalFile> table = new FileTable<>(this::activate, this::goUp);
  private final FolderBar bar;
  private final Label placeholder = new Label();
  private final BooleanProperty remoteReady = new SimpleBooleanProperty();

  /**
   * Null until the first folder is open.
   */
  private Path folder;
  /**
   * Told when another folder is open, except by {@link #openMirrored}.
   */
  private Consumer<Path> onOpened = _ -> {
  };
  private int lastListing;
  private boolean closed;

  /**
   * @param start     first folder
   * @param log       where every operation is added
   * @param onUpload  uploads the selected files
   * @param onMessage shows a problem, or clears the last one
   */
  LocalFilesPane(Path start, FileTools tools, OperationLog log, Runnable onUpload, Consumer<String> onMessage) {
    dialogs = tools.dialogs();
    this.log = log;
    this.onMessage = onMessage;
    path.setId("local-path");
    path.setAccessibleText(tr("localFilesPane.path"));
    path.setOnAction(_ -> openTyped());
    var favorites = new PlacesButton("local-places", new PlacesButton.Store() {
      @Override
      public Favorites load() throws IOException {
        return new Favorites(tools.places().local(), List.of());
      }

      @Override
      public void set(String folder, boolean favorite) throws IOException {
        tools.places().setLocal(folder, favorite);
      }

      @Override
      public void replace(Favorites before, Favorites after) throws IOException {
        tools.places().replaceLocal(before.own(), after.own());
      }
    }, dialogs, true, () -> folder == null ? "" : folder.toString(), chosen -> navigate(Path.of(chosen)),
        () -> FilesPane.type(path), onMessage);
    bar = new FolderBar("local", favorites, chosen -> navigate(Path.of(chosen)), this::goUp,
        () -> navigate(home()), () -> {
      onMessage.accept("");
      refresh();
    });
    var upload = Icons.button(FontAwesomeSolid.UPLOAD, "local-upload", tr("localFilesPane.upload"), onUpload);
    upload.disableProperty().bind(table.selectedCount().isEqualTo(0).or(remoteReady.not()));
    var rename = Icons.button(FontAwesomeSolid.I_CURSOR, "local-rename", tr("localFilesPane.renameButton"),
        this::rename);
    rename.disableProperty().bind(table.selectedCount().isNotEqualTo(1));
    var delete = Icons.button(FontAwesomeSolid.TRASH, "local-delete", tr("localFilesPane.deleteButton"),
        this::delete);
    delete.disableProperty().bind(table.selectedCount().isEqualTo(0));
    var newFile = Icons.button(FontAwesomeSolid.FILE, "local-new-file",
        tr("localFilesPane.newFileButton"), this::makeFile);
    newFile.setGraphic(Icons.icons(FontAwesomeSolid.FILE, FontAwesomeSolid.PLUS));
    var actions = new FlowPane(6, 6);
    Stream.of(upload,
            Icons.button(FontAwesomeSolid.FOLDER_PLUS, "local-new-folder",
                tr("localFilesPane.newFolderButton"), this::makeFolder),
            newFile, rename, delete)
        .map(IconSlot::new).forEach(actions.getChildren()::add);

    table.setId("local-table");
    table.setPlaceholder(placeholder);
    table.setDetailed(true);
    HBox.setHgrow(table, Priority.ALWAYS);
    var list = new HBox(6, common, table);
    list.setMinHeight(0);
    VBox.setVgrow(list, Priority.ALWAYS);
    widthProperty().subscribe(width -> common.setNamed(width.doubleValue() >= ROOM_FOR_NAMES));
    var title = new Label(tr("localFilesPane.title"));
    title.getStyleClass().add("side-title");
    getChildren().addAll(title, bar, path, actions, list);
    getStyleClass().add("files-side");
    setMinWidth(0);
    table.setOnDragDetected(event -> {
      var selected = table.selected();
      if (!selected.isEmpty()) {
        // As files, so they can also be dropped in other applications.
        var content = new ClipboardContent();
        content.putFiles(selected.stream().map(file -> file.path().toFile()).toList());
        var dragboard = table.startDragAndDrop(TransferMode.COPY);
        dragboard.setContent(content);
        DragGhost.setDragView(dragboard, DragGhost.filesTitle(selected.stream().map(file -> file.name()).toList()));
        event.consume();
      }
    });
    DragRelease.install(table);
    open(start);
    request(() -> CommonFolders.find(System.getenv(), home()), common::show,
        problem -> LOG.debug("The common folders are not available: {}", problem));
  }

  /**
   * Accepts drags, for example of remote files.
   */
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
        // A question must not be asked during the drag, nor while the pointer is still held.
        DragRelease.afterDrop(event, onDrop);
      }
    });
  }

  /**
   * Whether the remote folder can receive files.
   */
  BooleanProperty remoteReadyProperty() {
    return remoteReady;
  }

  PathSuggestions suggestions() {
    return suggestions;
  }

  FileTable<LocalFile> table() {
    return table;
  }

  /**
   * The open folder, or null if there is none.
   */
  Path folder() {
    return folder;
  }

  void back() {
    bar.back();
  }

  void forward() {
    bar.forward();
  }

  void goUp() {
    if (folder != null && folder.getParent() != null) {
      navigate(folder.getParent());
    }
  }

  void refresh() {
    if (folder != null) {
      open(folder);
    }
  }

  void activate(LocalFile file) {
    if (file.folder()) {
      navigate(file.path());
    }
  }

  void makeFolder() {
    make(tr("localFilesPane.newFolder"), tr("localFilesPane.createFolder"), "localFilesPane.folderNotCreated",
        LocalFiles::makeFolder);
  }

  void makeFile() {
    make(tr("localFilesPane.newFile"), tr("localFilesPane.createFile"), "localFilesPane.fileNotCreated",
        LocalFiles::makeFile);
  }

  /**
   * @param failure key of the text for a problem
   */
  private void make(String title, String action, String failure, Maker maker) {
    if (folder == null) {
      return;
    }
    var parent = folder;
    dialogs.askName(title, "")
        .ifPresent(name -> {
          onMessage.accept("");
          request(() -> {
            log.run(action, here(parent + "/" + name), () -> maker.make(parent, name));
            return true;
          }, _ -> open(folder, folder.equals(parent) ? name : ""), problem -> {
            refresh();
            onMessage.accept(tr(failure, problem));
          });
        });
  }

  void rename() {
    table.selectedOne().ifPresent(file -> dialogs.askName(tr("localFilesPane.renameTitle"), file.name())
        .ifPresent(name -> change(() -> log.run(tr("localFilesPane.rename"),
            here(file.path() + " → " + name), () -> LocalFiles.rename(file, name)))));
  }

  void delete() {
    var chosen = table.selected();
    if (!chosen.isEmpty() && dialogs.confirm(
        FilesPane.deleteQuestion(tr("localFilesPane.confirmDelete"), chosen), tr("common.delete"))) {
      change(() -> {
        for (var file : chosen) {
          log.run(tr("common.delete"), here(file.path()), () -> LocalFiles.delete(file));
        }
      });
    }
  }

  /**
   * Distinguishes it from the remote files in the log.
   */
  private static String here(Object target) {
    return tr("localFilesPane.here", target);
  }

  private static Path home() {
    return UserDirectories.home();
  }

  /**
   * The folder that a typed text means, which may start from the open one.
   */
  private Path typed(String text) {
    var typed = Path.of(UserDirectories.expandTilde(text));
    return folder == null ? typed : folder.resolve(typed);
  }

  private void findFolders(String parent, Consumer<List<String>> onFound) {
    try {
      var target = typed(parent);
      request(() -> LocalFiles.list(target).stream().filter(LocalFile::folder).map(LocalFile::name).toList(),
          // While typing, a folder that does not exist is not a problem.
          onFound, _ -> onFound.accept(List.of()));
    } catch (InvalidPathException _) {
      onFound.accept(List.of());
    }
  }

  private void openTyped() {
    var text = path.getText().strip();
    try {
      navigate(typed(text));
    } catch (InvalidPathException _) {
      onMessage.accept(tr("localFilesPane.badPath"));
    }
  }

  /**
   * Opens a folder that the user chose: the problem shown before was about something else.
   */
  private void navigate(Path target) {
    onMessage.accept("");
    open(target);
  }

  private void open(Path target) {
    open(target, "");
  }

  /**
   * Tells which folder is open, each time another one is.
   */
  void setOnOpened(Consumer<Path> listener) {
    onOpened = listener;
  }

  /**
   * Opens a folder to follow the other list. A problem is not shown: it goes to {@code onProblem}.
   *
   * @param onOpened receives the folder that is open
   */
  void openMirrored(Path target, Consumer<Path> onOpened, Consumer<String> onProblem) {
    open(target, "", onOpened, onProblem);
  }

  /**
   * @param toReveal name of a file to select, or an empty string
   */
  private void open(Path target, String toReveal) {
    open(target, toReveal, null, null);
  }

  /**
   * @param mirrored receives the folder if the other list asked for it, or null
   */
  private void open(Path target, String toReveal, Consumer<Path> mirrored, Consumer<String> onProblem) {
    int number = ++lastListing;
    placeholder.setText(tr("localFilesPane.loading"));
    request(() -> {
      return log.get(tr("localFilesPane.openFolder"), here(target), () -> {
        var resolved = LocalFiles.resolve(target);
        return new Listing(resolved, LocalFiles.list(resolved));
      });
    }, listing -> {
      if (number == lastListing) {
        boolean changed = !listing.folder().equals(folder);
        folder = listing.folder();
        suggestions.setPath(folder.toString());
        common.setCurrent(folder);
        bar.show(folder.toString());
        placeholder.setText(tr("localFilesPane.empty"));
        table.show(listing.files(), folder.getParent() != null);
        table.reveal(toReveal);
        if (mirrored != null) {
          mirrored.accept(folder);
        } else if (changed) {
          onOpened.accept(folder);
        }
      }
    }, problem -> {
      if (number == lastListing) {
        suggestions.setPath(folder == null ? "" : folder.toString());
        placeholder.setText("");
        if (folder == null && !target.equals(home())) {
          // The folder used last time may have been deleted.
          open(home());
          return;
        }
        if (onProblem != null) {
          onProblem.accept(problem);
          return;
        }
        onMessage.accept(problem);
      }
    });
  }

  /**
   * Shows the folder again even after a failure, because a part of the change may have been done.
   */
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
          var text = e.getMessage() == null ? tr("localFilesPane.failed") : e.getMessage();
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
}
