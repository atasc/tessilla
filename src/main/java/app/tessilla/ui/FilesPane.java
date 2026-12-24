package app.tessilla.ui;

import app.tessilla.files.*;
import app.tessilla.files.Places.Favorites;
import app.tessilla.files.Transfer.Conflict;
import app.tessilla.settings.EditorSettings.Editor;
import app.tessilla.storage.UserDirectories;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ObservableBooleanValue;
import javafx.beans.value.ObservableValue;
import javafx.css.PseudoClass;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import javafx.util.Subscription;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static app.tessilla.i18n.Texts.tr;

/**
 * Shows the files of a remote host and transfers them. It can also show the local files beside them,
 * which needs more space. Everything that waits for the server runs
 * on another thread. Use on the JavaFX thread only.
 */
final class FilesPane extends VBox implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(FilesPane.class);
  private static final PseudoClass DROP_TARGET = PseudoClass.getPseudoClass("drop-target");
  private static final Duration UPDATE_INTERVAL = Duration.millis(250);
  /**
   * How long the news that an edited file reached the server stays: one glance, then it gives the
   * room back to the lists. Problems and questions stay.
   */
  static final Duration UPLOADED_SHOWN = Duration.seconds(6);
  /**
   * Past this many files, or this many bytes together, editing asks first: each file is downloaded,
   * and an external program is started for each.
   */
  static final int MANY_TO_EDIT = 10;
  static final long HEAVY_TO_EDIT = 10L * 1024 * 1024;
  /**
   * Enough for a transfer of as many files as possible. With more, the list scrolls.
   */
  private static final double MAX_TRANSFERS_HEIGHT = 320;
  /**
   * Space around the transfers, inside their list.
   */
  private static final double TRANSFERS_BORDER = 4;
  private static final int MAX_NAMES_SHOWN = 5;
  /**
   * Marks remote files dragged inside the pane. Only their table knows which ones they are.
   */
  private static final DataFormat REMOTE_FILES = new DataFormat("application/x-tessilla-remote-files");

  interface Request<T> {
    T run(RemoteFiles remote) throws IOException;
  }

  private record Listing(String folder, List<RemoteFile> files) {
  }

  private final FileSource source;
  private final FileTools tools;
  private final FileDialogs dialogs;
  private final String host;
  private final TransferQueue transfers;
  private final Subscription transferLimit;
  private final OperationLog log;
  private final OperationLogPane logPane;
  /**
   * One thread, so the requests share a channel and run in order.
   */
  /**
   * Writes the last folders to the disk, which the interface must not wait for, one after the
   * other: the last folder opened is the one that stays.
   */
  private static final ExecutorService PLACES =
      Executors.newSingleThreadExecutor(Thread.ofVirtual().name("places").factory());
  private final ExecutorService requests =
      Executors.newSingleThreadExecutor(Thread.ofVirtual().name("files").factory());
  private final Timeline updates = new Timeline(new KeyFrame(UPDATE_INTERVAL, _ -> updateTransfers()));

  private final TextField path = new TextField();
  private final PathSuggestions suggestions = new PathSuggestions(path, "/", this::findFolders);
  private final TextField filter = new TextField();
  private final FileTable<RemoteFile> table = new FileTable<>(this::activate, this::goUp);
  private final FolderBar bar;
  private final VBox remoteSide = new VBox(6);
  private final FileActions fileActions;
  private final ExternalEdits externalEdits;
  /**
   * What to do when a transfer is complete, even if it was resumed.
   */
  private final Map<Transfer, Consumer<TransferRow>> whenDone = new HashMap<>();
  private final BooleanProperty wide = new SimpleBooleanProperty();
  private final BooleanProperty remoteReady = new SimpleBooleanProperty();
  private final Label placeholder = new Label();
  private final Label message = new Label();
  /**
   * What happened to the last change saved in an external editor.
   */
  private final Label editStatus = Messages.message(new Label(), Messages.Kind.INFO);
  private final PauseTransition hideEditStatus = new PauseTransition(UPLOADED_SHOWN);
  /**
   * The transfers, and the uploads that are still being checked.
   */
  private final VBox rows = new VBox();
  private final Button removeEnded = Icons.button(FontAwesomeSolid.BROOM, "files-remove-ended",
      tr("filesPane.removeEndedHelp"), () -> removeEnded());
  /**
   * Whether a change of folder in one list is repeated in the other one.
   */
  private final ToggleButton syncBrowse = new ToggleButton();
  /**
   * The folders that correspond while browsing is synchronized: a move from one is repeated from the other.
   */
  private Path syncedLocal;
  private String syncedRemote;

  private ContextMenu menu;
  /**
   * Null until it is needed.
   */
  private LocalFilesPane local;
  private SplitPane sides;
  /**
   * Holds the lists, or a page in their place.
   */
  private final StackPane body = new StackPane(remoteSide);
  /**
   * Not null while a text is being edited.
   */
  private TextEditorPane editor;
  private List<RemoteFile> files = List.of();
  private String folder = "";
  /**
   * Number of the last folder asked for. Older answers are ignored.
   */
  private int lastListing;
  private boolean closed;

  /**
   * Used by the request thread. Volatile because {@link #close} uses it too.
   */
  private volatile RemoteFiles channel;
  private volatile boolean channelClosed;

  /**
   * @param log            where every operation is added
   * @param host           key of the kind of session, for its favorite folders
   * @param terminalFolder folder reported by the shell, possibly as a URL, or an empty string
   * @param onInsert       types a text in the terminal, and returns whether it was possible
   * @param onWide         asks for more space, or for less; the answer is {@link #setWide}
   */
  FilesPane(FileSource source, FileTools tools, OperationLog log, String host, ObservableValue<String> terminalFolder,
            Predicate<String> onInsert, Consumer<Boolean> onWide, Runnable onClose) {
    this(source, tools, log, host, terminalFolder, onInsert, onWide, onClose, true);
  }

  /**
   * @param withTerminal whether there is a terminal to show in place of the local files, or to type in
   */
  FilesPane(FileSource source, FileTools tools, OperationLog log, String host, ObservableValue<String> terminalFolder,
            Predicate<String> onInsert, Consumer<Boolean> onWide, Runnable onClose, boolean withTerminal) {
    this.source = source;
    this.tools = tools;
    this.host = host;
    this.log = log;
    logPane = new OperationLogPane(log, () -> showLog(false));
    dialogs = tools.dialogs();
    fileActions = new FileActions(this, table, source, tools, log, host, onInsert);
    externalEdits = new ExternalEdits(new ExternalEdits.Host() {
      @Override
      public <T> void request(Request<T> request, Consumer<T> onResult, Consumer<String> onProblem) {
        FilesPane.this.request(request, onResult, onProblem);
      }

      @Override
      public OperationLog log() {
        return log;
      }

      @Override
      public void showProblem(String problem) {
        FilesPane.this.showProblem(problem);
      }

      @Override
      public void showStatus(Messages.Kind kind, String text) {
        showEditStatus(kind, text);
      }

      @Override
      public void saved() {
        refresh();
      }
    }, dialogs, tools.scratch(), tools.launcher());
    transfers = new TransferQueue(source, tools.partials(), tools.transfers().get(), log);
    // Ends with the pane, because the property lasts as long as Tessilla.
    transferLimit = tools.transfers().subscribe((_, limit) -> transfers.setLimit(limit.intValue()));

    path.setId("files-path");
    path.setAccessibleText(tr("filesPane.path"));
    path.setOnAction(_ -> open(path.getText().strip()));
    filter.setId("files-filter");
    filter.setPromptText(tr("filesPane.filter"));
    filter.textProperty().subscribe((_, _) -> showFiles());

    var here = Icons.button(FontAwesomeSolid.LOCATION_ARROW, "files-here", tr("filesPane.terminalFolder"),
        () -> terminalPath(terminalFolder.getValue()).ifPresent(this::open));
    here.disableProperty().bind(terminalFolder.map(text -> terminalPath(text).isEmpty()).orElse(true));
    showWhen(here, new SimpleBooleanProperty(withTerminal));
    var favorites = new PlacesButton("files-places", new PlacesButton.Store() {
      @Override
      public Favorites load() throws IOException {
        return tools.places().favorites(host);
      }

      @Override
      public void set(String chosen, boolean favorite) throws IOException {
        tools.places().setRemote(host, chosen, favorite);
      }

      @Override
      public void replace(Favorites before, Favorites after) throws IOException {
        tools.places().replace(host, before, after);
      }
    }, dialogs, false, () -> folder, this::open, () -> type(path), this::showProblem);
    bar = new FolderBar("files", favorites, this::open, this::goUp, () -> open(""), this::refresh);
    bar.getChildren().add(Icons.button(FontAwesomeSolid.TIMES, "files-close", tr("filesPane.close"), onClose));
    var nothingSelected = table.selectedCount().isEqualTo(0);
    var download = Icons.button(FontAwesomeSolid.DOWNLOAD, "files-download", tr("filesPane.downloadTo"),
        this::download);
    download.disableProperty().bind(nothingSelected);
    var copy = Icons.button(FontAwesomeSolid.DOWNLOAD, "files-copy",
        tr("filesPane.downloadHere"), this::downloadHere);
    copy.disableProperty().bind(nothingSelected);
    var upload = Icons.button(FontAwesomeSolid.FILE_UPLOAD, "files-upload", tr("filesPane.uploadFiles"),
        () -> upload(dialogs.chooseFiles()));
    var uploadFolder = Icons.button(FontAwesomeSolid.FOLDER, "files-upload-folder", tr("filesPane.uploadFolder"),
        () -> upload(dialogs.chooseFolder(tr("filesPane.chooseUpload")).stream().toList()));
    uploadFolder.setGraphic(Icons.icons(FontAwesomeSolid.FOLDER, FontAwesomeSolid.ARROW_UP));
    var sync = Icons.button(FontAwesomeSolid.EXCHANGE_ALT, "files-sync", tr("filesPane.sync"), this::showSync);
    sync.disableProperty().bind(remoteReady.not());
    showWhen(sync, wide);
    createSyncBrowse();
    // With the local files, there is no need to choose them in another window.
    showWhen(copy, wide);
    List.of(download, upload, uploadFolder).forEach(button -> showWhen(button, wide.not()));
    var layout = Icons.button(FontAwesomeSolid.COLUMNS, "files-wide", "", () -> onWide.accept(!wide.get()));
    showWhen(layout, new SimpleBooleanProperty(withTerminal));
    wide.subscribe(now -> {
      layout.setGraphic(Icons.icon(now ? FontAwesomeSolid.TERMINAL : FontAwesomeSolid.COLUMNS));
      layout.setAccessibleText(now ? tr("filesPane.showTerminal") : tr("filesPane.twoPanes"));
    });
    var newFile = Icons.button(FontAwesomeSolid.FILE, "files-new-file", tr("filesPane.newFileButton"),
        this::makeFile);
    newFile.setGraphic(Icons.icons(FontAwesomeSolid.FILE, FontAwesomeSolid.PLUS));
    var actions = new FlowPane(6, 6);
    Stream.of(copy, here, download,
            Icons.button(FontAwesomeSolid.FOLDER_PLUS, "files-new-folder", tr("filesPane.newFolderButton"),
                this::makeFolder),
            newFile, upload, uploadFolder, sync, syncBrowse, layout,
            Icons.button(FontAwesomeSolid.HISTORY, "files-log", tr("filesPane.log"),
                () -> showLog(!logPane.isVisible())))
        .map(IconSlot::new).forEach(actions.getChildren()::add);

    createTable();
    table.setPermissionsShown(source.hasPermissions());
    VBox.setVgrow(table, Priority.ALWAYS);

    message.setId("files-message");
    Messages.message(message, Messages.Kind.ERROR);
    var transferScroll = new ScrollPane(rows);
    transferScroll.setFitToWidth(true);
    transferScroll.setId("files-transfers");
    // By itself it would always have the same height, and hide most of the files being copied.
    transferScroll.prefViewportHeightProperty().bind(rows.heightProperty());
    transferScroll.setMaxHeight(MAX_TRANSFERS_HEIGHT);
    // When space is short, both lists would become smaller. Half of the pane is left for the files.
    transferScroll.minHeightProperty().bind(Bindings.min(MAX_TRANSFERS_HEIGHT,
        Bindings.min(rows.heightProperty().add(TRANSFERS_BORDER), heightProperty().divide(2))));
    // With several transfers that ended, one click removes them all.
    removeEnded.setAccessibleText(tr("filesPane.removeEnded"));
    removeEnded.setVisible(false);
    var spacer = new Region();
    HBox.setHgrow(spacer, Priority.ALWAYS);
    var transfersBar = new HBox(spacer, removeEnded);
    transfersBar.getStyleClass().add("transfers-bar");
    transfersBar.visibleProperty().bind(removeEnded.visibleProperty());
    transfersBar.managedProperty().bind(removeEnded.visibleProperty());
    rows.getChildren().subscribe(this::updateRemoveEnded);
    var transferList = new VBox(transfersBar, transferScroll);
    var hasTransfers = Bindings.isNotEmpty(rows.getChildren());
    transferList.visibleProperty().bind(hasTransfers);
    transferList.managedProperty().bind(hasTransfers);

    var title = new Label(tr("filesPane.server"));
    title.getStyleClass().add("side-title");
    showWhen(title, wide);
    remoteSide.getChildren().addAll(title, bar, path, actions, filter, table);
    remoteSide.getStyleClass().add("files-side");
    remoteSide.setMinWidth(0);
    body.setMinSize(0, 0);
    VBox.setVgrow(body, Priority.ALWAYS);
    // Above both lists: below them, it would be far from what the user is looking at.
    editStatus.setId("files-edit-status");
    hideEditStatus.setOnFinished(_ -> editStatus.setText(""));
    getChildren().addAll(message, editStatus, body, transferList, logPane);
    getStyleClass().add("files-pane");
    setMinWidth(0);
    installDrop();
    // JavaFX does not close it when the click is on the list that opened it. The click goes on, so
    // a right click selects the file under the mouse before the new menu opens.
    addEventFilter(MouseEvent.MOUSE_PRESSED, _ -> menu.hide());
    updates.setCycleCount(Animation.INDEFINITE);
    // Where the user was last time; if it is not there any more, in the initial folder.
    var last = startRemote();
    open(last, "", false, last.isEmpty() ? null : () -> open(""));
  }

  boolean isWide() {
    return wide.get();
  }

  /**
   * Shows or hides the local files. Both lists stay as they are.
   */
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
      boolean listsShown = body.getChildren().remove(remoteSide);
      sides.getItems().setAll(local, remoteSide);
      sides.setDividerPositions(0.5);
      if (listsShown) {
        body.getChildren().add(sides);
      }
    } else {
      // The local list is not visible: it must not change by itself.
      syncBrowse.setSelected(false);
      boolean listsShown = body.getChildren().remove(sides);
      sides.getItems().clear();
      if (listsShown) {
        body.getChildren().add(remoteSide);
      }
    }
  }

  private void showLog(boolean show) {
    logPane.setActive(show);
  }

  /**
   * Shows how saving an edited file went. Good news goes away by itself.
   */
  void showEditStatus(Messages.Kind kind, String text) {
    hideEditStatus.stop();
    Messages.show(editStatus, kind, text);
    if (kind == Messages.Kind.SUCCESS) {
      hideEditStatus.playFromStart();
    }
  }

  void showPage(Node page) {
    message.setText("");
    body.getChildren().setAll(page);
    page.requestFocus();
  }

  /**
   * Whether no page is in their place.
   */
  boolean showsLists() {
    return body.getChildren().getFirst() == (wide.get() ? sides : remoteSide);
  }

  void showLists() {
    editor = null;
    message.setText("");
    body.getChildren().setAll(wide.get() ? sides : remoteSide);
    focusFiles();
  }

  void showProblem(String problem) {
    message.setText(problem);
  }

  private void createLocal() {
    local = new LocalFilesPane(startFolder(), tools, log, this::uploadSelected, this::showProblem);
    local.remoteReadyProperty().bind(remoteReady);
    local.setOnOpened(opened -> {
      rememberLocal(opened.toString());
      followLocal(opened);
    });
    local.acceptDrops(DROP_TARGET, event -> event.getGestureSource() == table
        && event.getDragboard().hasContent(REMOTE_FILES), this::downloadHere);
    installKeys(local.table(), table, new Keys(
        local.table()::openSelected, local::goUp, local::back, local::forward, local::delete,
        local::rename, local::refresh, this::uploadSelected, () -> {
    }, () -> {
    }, local::makeFolder,
        local::makeFile));
    sides = new SplitPane();
  }

  /**
   * The local folder used last time with this host, or the home folder.
   */
  private Path startFolder() {
    var home = UserDirectories.home();
    try {
      return tools.places().lastLocal(host).map(Path::of).filter(Path::isAbsolute).orElse(home);
    } catch (IOException | InvalidPathException e) {
      LOG.debug("The last local folder is not available", e);
      return home;
    }
  }

  /**
   * The last menu of the remote files that was opened.
   */
  ContextMenu menu() {
    return menu;
  }

  /**
   * The local files, or null if they were never shown.
   */
  LocalFilesPane local() {
    return local;
  }

  void focusFiles() {
    // The split pane puts its contents in the scene only when its style is applied.
    applyCss();
    var shown = body.getChildren().getFirst();
    (shown == sides || shown == remoteSide ? table : shown).requestFocus();
  }

  /**
   * Lets the user type another path. Waits until the menu that asked for it has closed.
   */
  static void type(TextField path) {
    Platform.runLater(() -> {
      path.requestFocus();
      path.selectAll();
    });
  }

  private static void showWhen(Node node, ObservableBooleanValue condition) {
    node.visibleProperty().bind(condition);
    node.managedProperty().bind(condition);
  }

  /**
   * Whether closing the pane would interrupt a transfer or lose some text.
   */
  boolean isBusy() {
    return transfers.isBusy() || fileActions.isBusy() || hasUnsavedText() || externalEdits.isBusy();
  }

  private boolean hasUnsavedText() {
    return editor != null && editor.hasUnsavedText();
  }

  /**
   * Returns whether the pane can be closed, asking what is needed.
   */
  boolean confirmClose() {
    return confirmLosingText() && (!transfers.isBusy() || dialogs.confirm(
        tr("filesPane.confirmClose"), tr("filesPane.closeAndCancel")))
        && confirmStoppingCommands();
  }

  /**
   * Like {@link #confirmClose}, before ending the connection with {@code close(true)}.
   */
  boolean confirmDisconnect() {
    return confirmLosingText() && (!transfers.isBusy() || dialogs.confirm(
        tr("filesPane.confirmDisconnect"), tr("filesPane.stop"))) && confirmStoppingCommands();
  }

  private boolean confirmStoppingCommands() {
    return !fileActions.isBusy() || dialogs.confirm(
        tr("filesPane.confirmCommands"), tr("filesPane.stop"));
  }

  /**
   * Returns whether the text being edited, if any, can be thrown away.
   */
  boolean confirmLosingText() {
    return editor == null || editor.confirmLosingText();
  }

  /**
   * Cancels the transfers and closes the channels, without waiting for the server.
   */
  @Override
  public void close() {
    close(false);
  }

  /**
   * @param resumable whether the same transfers can continue later, for example after reconnecting
   */
  void close(boolean resumable) {
    if (closed) {
      return;
    }
    closed = true;
    hideEditStatus.stop();
    updates.stop();
    transferLimit.unsubscribe();
    logPane.setActive(false);
    fileActions.close();
    // Changes saved just now are still uploaded, if the channel is open.
    externalEdits.check();
    externalEdits.close();
    if (resumable) {
      transfers.closeKeepingFiles();
    } else {
      transfers.close();
    }
    if (local != null) {
      local.close();
      if (local.folder() != null) {
        rememberLocal(local.folder().toString());
      }
    }
    channelClosed = true;
    var open = channel;
    requests.shutdown();
    if (open != null) {
      Thread.ofVirtual().start(() -> closeQuietly(open));
    }
  }

  private void rememberLocal(String last) {
    PLACES.execute(() -> {
      try {
        tools.places().setLastLocal(host, last);
      } catch (IOException e) {
        LOG.debug("Could not remember the local folder", e);
      }
    });
  }

  private void rememberRemote(String last) {
    PLACES.execute(() -> {
      try {
        tools.places().setLastRemote(host, last);
      } catch (IOException e) {
        LOG.debug("Could not remember the remote folder", e);
      }
    });
  }

  /**
   * The remote folder used last time with this host, or an empty string for the initial one.
   */
  private String startRemote() {
    try {
      return tools.places().lastRemote(host).orElse("");
    } catch (IOException e) {
      LOG.debug("The last remote folder is not available", e);
      return "";
    }
  }

  // --- Browsing ---

  /**
   * Opens a folder, or the initial one if the path is empty.
   */
  private void open(String target) {
    open(target, "");
  }

  /**
   * @param toReveal name of a file to select, even if the filter would hide it, or an empty string
   */
  private void open(String target, String toReveal) {
    open(target, toReveal, false);
  }

  /**
   * @param mirrored whether the local list asked for it, to follow its change
   */
  private void open(String target, String toReveal, boolean mirrored) {
    open(target, toReveal, mirrored, null);
  }

  /**
   * @param onFailure what to do in place of saying the problem, or null
   */
  private void open(String target, String toReveal, boolean mirrored, Runnable onFailure) {
    int number = ++lastListing;
    placeholder.setText(tr("filesPane.loading"));
    request(remote -> {
      return log.get(tr("filesPane.openFolder"),
          target.isEmpty() ? tr("filesPane.initialFolder") : target, () -> {
            var resolved = target.isEmpty() ? remote.home() : remote.resolve(target);
            return new Listing(resolved, remote.list(resolved));
          });
    }, listing -> {
      if (number != lastListing) {
        return;
      }
      boolean changed = !listing.folder().equals(folder);
      if (changed) {
        filter.clear();
      }
      folder = listing.folder();
      if (changed) {
        rememberRemote(folder);
      }
      remoteReady.set(true);
      files = listing.files();
      suggestions.setPath(folder);
      bar.show(folder);
      if (!toReveal.isEmpty() && !matchesFilter(toReveal)) {
        filter.clear();
      }
      showFiles();
      table.reveal(toReveal);
      if (mirrored) {
        // A link may lead somewhere else: what counts is the folder that is open.
        syncedRemote = syncBrowse.isSelected() ? folder : null;
      } else if (changed) {
        followRemote();
      }
    }, problem -> {
      if (number == lastListing) {
        // Stay in the current folder.
        suggestions.setPath(folder);
        placeholder.setText("");
        if (onFailure != null) {
          onFailure.run();
        } else if (mirrored) {
          stopSyncBrowse(problem);
        } else {
          message.setText(problem);
        }
      }
    });
  }

  PathSuggestions suggestions() {
    return suggestions;
  }

  /**
   * Unlike the other requests it leaves the messages and the log alone: the user is only typing.
   */
  private void findFolders(String parent, Consumer<List<String>> onFound) {
    if (!folder.isEmpty() && parent.equals(RemoteFiles.join(folder, ""))) {
      onFound.accept(folderNames(files));
      return;
    }
    try {
      requests.execute(() -> {
        List<String> found = List.of();
        var open = channel;
        // A suggestion is not a reason to connect again.
        if (open != null && open.isOpen()) {
          try {
            found = folderNames(open.list(parent.isEmpty() ? open.home() : open.resolve(parent)));
          } catch (IOException | RuntimeException e) {
            LOG.debug("No folders to suggest", e);
          }
        }
        var names = found;
        answer(() -> onFound.accept(names));
      });
    } catch (RejectedExecutionException _) {
      // The pane was closed.
    }
  }

  private static List<String> folderNames(List<RemoteFile> files) {
    return files.stream().filter(RemoteFile::folder).map(RemoteFile::name).toList();
  }

  // --- Synchronized browsing ---

  private void createSyncBrowse() {
    syncBrowse.setGraphic(Icons.icon(FontAwesomeSolid.LINK));
    syncBrowse.setId("files-sync-browse");
    syncBrowse.setAccessibleText(tr("filesPane.syncBrowse"));
    syncBrowse.setMinWidth(ToggleButton.USE_PREF_SIZE);
    syncBrowse.getStyleClass().add("icon-button");
    syncBrowse.disableProperty().bind(remoteReady.not());
    showWhen(syncBrowse, wide);
    syncBrowse.selectedProperty().subscribe(selected -> {
      if (!selected) {
        syncedLocal = null;
        syncedRemote = null;
      } else if (local == null || local.folder() == null || folder.isEmpty()) {
        syncBrowse.setSelected(false);
      } else {
        syncedLocal = local.folder();
        syncedRemote = folder;
        message.setText("");
      }
    });
  }

  /**
   * Whether a change of folder in one list is repeated in the other one.
   */
  boolean isSyncBrowsing() {
    return syncBrowse.isSelected();
  }

  /**
   * The user opened another remote folder: the local list makes the same move.
   */
  private void followRemote() {
    if (!syncBrowse.isSelected() || folder.equals(syncedRemote)) {
      return;
    }
    var target = SyncedBrowsing.apply(syncedLocal, SyncedBrowsing.between(syncedRemote, folder));
    syncedRemote = folder;
    if (target.isEmpty()) {
      stopSyncBrowse(tr("filesPane.syncBrowseNoMatch"));
      return;
    }
    syncedLocal = target.get();
    local.openMirrored(target.get(), opened -> {
      rememberLocal(opened.toString());
      if (syncBrowse.isSelected()) {
        syncedLocal = opened;
      }
    }, this::stopSyncBrowse);
  }

  /**
   * The user opened another local folder: the remote list makes the same move.
   */
  private void followLocal(Path opened) {
    if (!syncBrowse.isSelected() || opened.equals(syncedLocal)) {
      return;
    }
    var target = SyncedBrowsing.between(syncedLocal, opened)
        .flatMap(move -> SyncedBrowsing.apply(syncedRemote, move));
    syncedLocal = opened;
    if (target.isEmpty()) {
      stopSyncBrowse(tr("filesPane.syncBrowseNoMatch"));
      return;
    }
    syncedRemote = target.get();
    open(target.get(), "", true);
  }

  private void stopSyncBrowse(String problem) {
    syncBrowse.setSelected(false);
    message.setText(tr("filesPane.syncBrowseStopped", problem));
  }

  private void refresh() {
    open(folder);
  }

  /**
   * @param toReveal name of a file to select, or an empty string
   */
  void refresh(String toReveal) {
    if (!closed) {
      open(folder, toReveal);
    }
  }

  /**
   * The open folder, or an empty string before the first one.
   */
  String folder() {
    return folder;
  }

  /**
   * Every name in the open folder, even if the filter hides it.
   */
  Set<String> names() {
    return files.stream().map(RemoteFile::name).collect(Collectors.toSet());
  }

  /**
   * Copies the names of the selected files, if their list has the keyboard.
   */
  void copyNames() {
    if (table.isFocused()) {
      fileActions.copyNames();
    }
  }

  private void goUp() {
    if (!folder.isEmpty()) {
      open(RemoteFiles.parentOf(folder));
    }
  }

  private void showFiles() {
    table.show(files.stream()
        .filter(file -> matchesFilter(file.name()))
        .toList(), FolderBar.hasParent(folder));
    placeholder.setText(files.isEmpty() ? tr("filesPane.empty") : tr("filesPane.noMatches"));
  }

  private boolean matchesFilter(String name) {
    return name.toLowerCase(Locale.ROOT).contains(filter.getText().strip().toLowerCase(Locale.ROOT));
  }

  private void createTable() {
    table.setId("files-table");
    table.setPlaceholder(placeholder);
    menu = createMenu();
    // A menu that belonged to the table would make its keys work in the whole window, even in the
    // terminal. Here they are only shown.
    table.setOnContextMenuRequested(event -> {
      menu.hide();
      menu = createMenu();
      menu.show(table, event.getScreenX(), event.getScreenY());
      event.consume();
    });
    installKeys(table, null, new Keys(table::openSelected, this::goUp, bar::back, bar::forward,
        this::delete, this::rename, this::refresh, this::downloadHere, this::edit,
        this::changeAttributes, this::makeFolder, this::makeFile));
    fileActions.installKeys();
    table.setOnDragDetected(event -> {
      if (wide.get() && !table.selected().isEmpty()) {
        var content = new ClipboardContent();
        content.put(REMOTE_FILES, "");
        var dragboard = table.startDragAndDrop(TransferMode.COPY);
        dragboard.setContent(content);
        // They can be dropped only on the local files of Tessilla: not on the desktop, which wants
        // files that are already there.
        DragGhost.setDragViewOnlyInside(dragboard,
            DragGhost.filesTitle(table.selected().stream().map(file -> file.name()).toList()));
        event.consume();
      }
    });
    DragRelease.install(table);
  }

  /**
   * What the keys do in a list.
   */
  private record Keys(Runnable open, Runnable up, Runnable back, Runnable forward, Runnable delete, Runnable rename,
                      Runnable refresh,
                      Runnable copy, Runnable edit, Runnable attributes, Runnable newFolder,
                      Runnable newFile) {
  }

  /**
   * @param other list that Tab goes to, or null for the local one
   */
  private void installKeys(FileTable<?> list, FileTable<?> other, Keys keys) {
    // A filter, because otherwise the list would use some of these keys itself.
    // The side buttons of the mouse, as in the file managers and the browsers.
    list.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
      switch (event.getButton()) {
        case BACK -> keys.back().run();
        case FORWARD -> keys.forward().run();
        default -> {
          return;
        }
      }
      event.consume();
    });
    list.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
      // Alt with the arrows already moves among the panes.
      if (event.getCode() == KeyCode.BACK_SPACE && event.isAltDown() && !event.isControlDown()
          && !event.isMetaDown()) {
        (event.isShiftDown() ? keys.forward() : keys.back()).run();
        event.consume();
        return;
      }
      if (event.isAltDown() || event.isMetaDown()) {
        return;
      }
      if (event.isShiftDown()) {
        if (event.getCode() == KeyCode.F4 && !event.isControlDown()) {
          keys.newFile().run();
          event.consume();
        }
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
        case DELETE, F8 -> keys.delete().run();
        case F2 -> keys.rename().run();
        case F4 -> keys.edit().run();
        case F7 -> keys.newFolder().run();
        case F9 -> keys.attributes().run();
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

  /**
   * A new one each time, for the files that are selected now.
   */
  private ContextMenu createMenu() {
    fileActions.clearMenu();
    var open = item(tr("filesPane.openFolder"), "files-menu-open",
        () -> table.selectedOne().ifPresent(this::activate));
    var download = item(tr("filesPane.download"), "files-menu-download", () -> {
      if (wide.get()) {
        downloadHere();
      } else {
        download();
      }
    });
    var rename = item(tr("filesPane.renameMenu"), "files-menu-rename", this::rename);
    var delete = item(tr("filesPane.deleteMenu"), "files-menu-delete", this::delete);
    var edit = editMenu();
    var attributes = item(tr(source.editsAccess() && !source.hasPermissions() ? "filesPane.accessMenu"
        : "filesPane.attributesMenu"), "files-menu-attributes", this::changeAttributes);
    delete.setAccelerator(new KeyCodeCombination(KeyCode.F8));
    rename.setAccelerator(new KeyCodeCombination(KeyCode.F2));
    attributes.setAccelerator(new KeyCodeCombination(KeyCode.F9));
    var newFolder = item(tr("filesPane.newFolderMenu"), "files-menu-new-folder", this::makeFolder);
    newFolder.setAccelerator(new KeyCodeCombination(KeyCode.F7));
    var newFile = item(tr("filesPane.newFileMenu"), "files-menu-new-file", this::makeFile);
    newFile.setAccelerator(new KeyCodeCombination(KeyCode.F4, KeyCombination.SHIFT_DOWN));
    var menu = new ContextMenu(open, edit, download, fileActions.duplicateItem(), fileActions.moveItem(),
        delete, rename, new SeparatorMenuItem(),
        fileActions.copyItem(), fileActions.pasteItem(), new SeparatorMenuItem(),
        fileActions.commandsMenu(), fileActions.namesMenu(), new SeparatorMenuItem(),
        attributes, new SeparatorMenuItem(), newFolder, newFile);
    fileActions.updateMenu();
    // With one list, this key shows it again.
    download.setAccelerator(wide.get() ? new KeyCodeCombination(KeyCode.F5) : null);
    var one = table.selectedOne();
    open.setDisable(one.filter(RemoteFile::folder).isEmpty());
    edit.setDisable(filesToEdit().isEmpty());
    attributes.setDisable(!(source.hasPermissions() || source.editsAccess()) || table.selected().isEmpty()
        || table.selected().stream().anyMatch(RemoteFile::link));
    rename.setDisable(one.isEmpty());
    download.setDisable(table.selected().isEmpty());
    delete.setDisable(table.selected().isEmpty());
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

  private interface Maker {
    void make(RemoteFiles remote, String path) throws IOException;
  }

  private void makeFolder() {
    make(tr("filesPane.newFolder"), tr("filesPane.createFolder"), "filesPane.folderNotCreated",
        RemoteFiles::makeFolder);
  }

  private void makeFile() {
    make(tr("filesPane.newFile"), tr("filesPane.createFile"), "filesPane.fileNotCreated", RemoteFiles::makeFile);
  }

  /**
   * @param failure key of the text for a problem
   */
  private void make(String title, String action, String failure, Maker maker) {
    if (folder.isEmpty()) {
      return;
    }
    var parent = folder;
    dialogs.askName(title, "").ifPresent(name -> request(remote -> {
      log.run(action, RemoteFiles.join(parent, name),
          () -> maker.make(remote, RemoteFiles.join(parent, RemoteFile.checkName(name))));
      return true;
    }, _ -> open(folder, folder.equals(parent) ? name : ""), problem -> {
      refresh();
      message.setText(tr(failure, problem));
    }));
  }

  private void rename() {
    table.selectedOne().ifPresent(file -> dialogs.askName(tr("filesPane.rename"), file.name())
        .ifPresent(name -> change(remote -> log.run(tr("filesPane.rename"), file.path() + " → " + name,
            () -> remote.rename(file, name)))));
  }

  private void delete() {
    var chosen = table.selected();
    if (chosen.isEmpty()) {
      return;
    }
    var question = deleteQuestion(tr("filesPane.confirmDelete"), chosen);
    if (dialogs.confirm(question, tr("common.delete"))) {
      change(remote -> {
        for (var file : chosen) {
          log.run(tr("common.delete"), file.path(), () -> remote.delete(file));
        }
      });
    }
  }

  private void changeAttributes() {
    var chosen = table.selected();
    if (chosen.isEmpty()) {
      return;
    }
    if (!source.hasPermissions()) {
      if (source.editsAccess() && getScene() != null) {
        showProblem("");
        source.editAccess(getScene().getWindow(), chosen);
      }
      return;
    }
    if (chosen.stream().anyMatch(RemoteFile::link)) {
      showProblem(tr("filesPane.linkAttributes"));
      return;
    }
    dialogs.askAttributes(chosen).ifPresent(wanted -> {
      if (wanted.contents() && !dialogs.confirm(tr("filesPane.confirmContents",
          names(chosen.stream().map(RemoteFile::path).toList())), tr("filesPane.changeAll"))) {
        return;
      }
      change(remote -> {
        for (var file : chosen) {
          // First the owner, because changing it can also remove some permissions.
          if (!wanted.owner().isEmpty() || !wanted.group().isEmpty()) {
            log.run(tr("filesPane.changeOwner"), file.path(), () ->
                remote.changeOwner(file, wanted.owner(), wanted.group(), wanted.contents()));
          }
          if (wanted.permissions().isPresent()) {
            log.run(tr("filesPane.changePermissions"), file.path(), () -> remote.changePermissions(
                file, wanted.permissions().getAsInt(), wanted.contents()));
          }
        }
      });
    });
  }

  /**
   * The editors that can open the selected file.
   */
  private Menu editMenu() {
    var menu = new Menu(tr("common.edit"));
    menu.setId("files-menu-edit");
    var usual = item(tr("common.edit"), "files-menu-edit-default", this::edit);
    usual.setAccelerator(new KeyCodeCombination(KeyCode.F4));
    menu.getItems().addAll(usual, new SeparatorMenuItem());
    var editors = tools.editors().get().editors();
    for (int i = 0; i < editors.size(); i++) {
      var editor = editors.get(i);
      var choice = item(editor.label(), editor.internal() ? "files-menu-edit-internal" : "files-menu-editor-" + i,
          () -> editWith(editor));
      // Names chosen by the user: an underscore must not become a shortcut.
      choice.setMnemonicParsing(false);
      menu.getItems().add(choice);
    }
    menu.getItems().addAll(new SeparatorMenuItem(),
        item(tr("filesPane.editWith"), "files-menu-edit-with", this::editWithCommand),
        item(tr("filesPane.configureEditors"), "files-menu-edit-configure", tools.configureEditors()));
    return menu;
  }

  /**
   * Opens each selected file with the first editor whose mask matches its name.
   */
  private void edit() {
    var files = filesToEdit();
    if (files.isEmpty() || !worthEditing(files)) {
      return;
    }
    var editors = tools.editors().get();
    var byEditor = new LinkedHashMap<Editor, List<RemoteFile>>();
    for (var file : files) {
      byEditor.computeIfAbsent(editors.editorFor(file.name()), _ -> new ArrayList<>()).add(file);
    }
    var problems = new ArrayList<String>();
    var inside = Optional.<RemoteFile>empty();
    for (var entry : byEditor.entrySet()) {
      var file = edit(entry.getKey(), entry.getValue(), problems);
      inside = inside.or(() -> file);
    }
    finishEdit(inside, problems);
  }

  /**
   * Asks for the command of a program, and opens the selected files with it.
   */
  private void editWithCommand() {
    if (filesToEdit().isEmpty()) {
      return;
    }
    dialogs.askText(tr("filesPane.editWith"), tr("filesPane.editWithHelp"), "").ifPresent(command -> {
      try {
        editWith(new Editor(command, command, "*"));
      } catch (IllegalArgumentException e) {
        showProblem(e.getMessage());
      }
    });
  }

  private void editWith(Editor editor) {
    var files = filesToEdit();
    if (!files.isEmpty() && worthEditing(files)) {
      var problems = new ArrayList<String>();
      finishEdit(edit(editor, files, problems), problems);
    }
  }

  /**
   * The selected files that can be edited: not folders.
   */
  private List<RemoteFile> filesToEdit() {
    return table.selected().stream().filter(RemoteFile::regular).toList();
  }

  /**
   * Many files, or heavy ones, are opened only if the user agrees.
   */
  private boolean worthEditing(List<RemoteFile> files) {
    long total = files.stream().mapToLong(RemoteFile::size).sum();
    if (files.size() <= MANY_TO_EDIT && total <= HEAVY_TO_EDIT) {
      return true;
    }
    return dialogs.confirm(tr("filesPane.confirmEdit", files.size(), TransferRow.size(total)),
        tr("filesPane.openFile"));
  }

  /**
   * Opens the files with an external editor, and adds why some were left out to the problems.
   *
   * @return the file for the internal editor, which opens later
   */
  private Optional<RemoteFile> edit(Editor editor, List<RemoteFile> files, List<String> problems) {
    long max = editor.internal() ? RemoteText.MAX_BYTES : ExternalEdits.MAX_BYTES;
    var tooLarge = files.stream().filter(file -> file.size() > max).map(RemoteFile::path).toList();
    if (!tooLarge.isEmpty()) {
      problems.add(tr("filesPane.tooLargeToEdit", editor.label(), TransferRow.size(max), names(tooLarge)));
    }
    var fitting = files.stream().filter(file -> file.size() <= max).toList();
    if (editor.internal()) {
      // It takes the place of the lists: one file at a time.
      if (fitting.size() > 1) {
        problems.add(tr("filesPane.oneInside", RemoteFile.visible(fitting.getFirst().path())));
      }
      return fitting.stream().findFirst();
    }
    for (var file : fitting) {
      request(remote -> log.get(tr("filesPane.openFile"), file.path(),
              () -> RemoteCopy.load(remote, file, ExternalEdits.MAX_BYTES)),
          copy -> externalEdits.open(copy, editor), this::showProblem);
    }
    return Optional.empty();
  }

  /**
   * Opens the file in the editor of this pane, if there is one, and tells what was left out. The
   * editor would hide anything told before it opens.
   */
  private void finishEdit(Optional<RemoteFile> inside, List<String> problems) {
    var told = String.join("\n", problems);
    if (inside.isPresent()) {
      editInside(inside.get(), told);
    } else if (!told.isEmpty()) {
      showProblem(told);
    }
  }

  /**
   * Opens a file in the editor of this pane.
   */
  private void editInside(RemoteFile file, String notice) {
    request(remote -> log.get(tr("filesPane.openFile"), file.path(),
        () -> RemoteText.load(remote, file)), text -> {
      if (!showsLists()) {
        // Another page was opened while the file was loading.
        return;
      }
      try {
        editor = new TextEditorPane(this, dialogs, text, tools.editors().get(), this::refresh,
            this::showLists);
        showPage(editor);
        if (!notice.isEmpty()) {
          showProblem(notice);
        }
      } catch (IllegalArgumentException e) {
        showProblem(e.getMessage());
      }
    }, this::showProblem);
  }

  private void showSync() {
    if (local == null || local.folder() == null || folder.isEmpty()) {
      return;
    }
    showPage(new SyncPane(this, dialogs, local.folder(), folder, (comparison, chosen) -> {
      showLists();
      follow(comparison.apply(transfers, chosen));
    }, this::showLists));
  }

  static String deleteQuestion(String question, List<? extends FileEntry> chosen) {
    boolean folders = chosen.stream().anyMatch(file -> file.folder() && !file.link());
    return question + "\n\n" + names(chosen.stream().map(FileEntry::name).toList())
        + (folders ? "\n\n" + tr("filesPane.deleteContents") : "")
        + "\n\n" + tr("filesPane.noUndo");
  }

  private interface Change {
    void run(RemoteFiles remote) throws IOException;
  }

  /**
   * Shows the folder again even after a failure, because a part of the change may have been done.
   */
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

  void upload(List<Path> sources) {
    var target = folder;
    if (sources.isEmpty() || target.isEmpty()) {
      return;
    }
    if (sources.stream().anyMatch(source -> source.getFileName() == null)) {
      showProblem(tr("filesPane.wholeDisk"));
      return;
    }
    if (rows.getChildren().stream().anyMatch(row -> row instanceof UploadCheck check
        && check.isFor(sources, target))) {
      // The same files were dropped again while waiting. A second question would be confusing.
      return;
    }
    var check = new UploadCheck[1];
    check[0] = new UploadCheck(sources, target, () -> rows.getChildren().remove(check[0]));
    rows.getChildren().addFirst(check[0]);
    var names = sources.stream().map(source -> source.getFileName().toString()).toList();
    request(remote -> log.get(tr("filesPane.findExisting"), target, () -> remote.findExisting(target, names)),
        existing -> startUpload(check[0], sources, target, existing), problem -> {
          if (rows.getChildren().remove(check[0])) {
            message.setText(problem);
          }
        });
  }

  private void startUpload(UploadCheck check, List<Path> sources, String target, List<String> existing) {
    if (!rows.getChildren().contains(check)) {
      // Cancelled.
      return;
    }
    Optional<Conflict> conflict;
    try {
      check.waitForUser();
      // Until there is an answer, the check stays in the list and the same files are ignored.
      conflict = conflict(existing, tr("filesPane.existOnServer"));
    } finally {
      rows.getChildren().remove(check);
    }
    conflict.filter(chosen -> !allSkipped(chosen, existing,
            sources.stream().filter(source -> !Files.isDirectory(source))
                .map(source -> source.getFileName().toString()).toList(), sources.size()))
        .ifPresent(chosen -> follow(transfers.upload(sources, target, chosen)));
  }

  private void download() {
    var chosen = table.selected();
    if (chosen.isEmpty()) {
      return;
    }
    dialogs.chooseFolder(tr("filesPane.chooseDownload")).ifPresent(target -> download(chosen, target));
  }

  /**
   * Downloads the selected files into the local folder that is open.
   */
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
    conflict(existing, tr("filesPane.existIn", target))
        .filter(conflict -> !allSkipped(conflict, existing,
            chosen.stream().filter(file -> !file.folder()).map(RemoteFile::name).toList(), chosen.size()))
        .ifPresent(conflict -> follow(transfers.download(chosen, target, conflict)));
  }

  /**
   * Downloads into a folder that is empty. When everything is complete, calls the action with its row.
   */
  void download(List<RemoteFile> chosen, Path target, Consumer<TransferRow> onDone) {
    var transfer = transfers.download(chosen, target, Conflict.SKIP);
    whenDone.put(transfer, onDone);
    follow(transfer);
  }

  void addRow(TaskRow row) {
    rows.getChildren().addFirst(row);
  }

  void removeRow(TaskRow row) {
    rows.getChildren().remove(row);
  }

  /**
   * Whether skipping leaves nothing to transfer: every chosen item is a file that exists. A folder
   * that exists is still merged, so it may receive new files.
   *
   * @param files names of the chosen items that are not folders
   * @param count how many items were chosen
   */
  static boolean allSkipped(Conflict conflict, List<String> existing, List<String> files, int count) {
    return conflict == Conflict.SKIP && files.size() == count && existing.containsAll(files);
  }

  /**
   * Without conflicts, files created by others in the meantime are kept.
   */
  private Optional<Conflict> conflict(List<String> existing, String heading) {
    return existing.isEmpty()
        ? Optional.of(Conflict.SKIP)
        : dialogs.askConflict(heading + "\n\n" + names(existing) + "\n\n" + tr("filesPane.conflictHelp"));
  }

  private void follow(Transfer transfer) {
    message.setText("");
    rows.getChildren().addFirst(createRow(transfer));
    updates.play();
  }

  private TransferRow createRow(Transfer transfer) {
    return new TransferRow(transfer, new TransferRow.Actions() {
      @Override
      public void pause(Transfer running) {
        transfers.pause(running);
      }

      @Override
      public void resume(TransferRow row) {
        var resumed = transfers.resume(row.transfer());
        var onDone = whenDone.remove(row.transfer());
        if (onDone != null) {
          whenDone.put(resumed, onDone);
        }
        rows.getChildren().set(rows.getChildren().indexOf(row), createRow(resumed));
        updates.play();
      }

      @Override
      public void cancel(Transfer running) {
        transfers.cancel(running);
      }

      @Override
      public void remove(TransferRow row) {
        removeTransfer(row);
      }
    });
  }

  private void removeTransfer(TransferRow row) {
    transfers.discard(row.transfer());
    whenDone.remove(row.transfer());
    rows.getChildren().remove(row);
  }

  private List<TransferRow> endedRows() {
    return rows.getChildren().stream().filter(TransferRow.class::isInstance).map(TransferRow.class::cast)
        .filter(TransferRow::ended).toList();
  }

  /**
   * Removes the transfers that ended. Those that can resume stay, with their incomplete files.
   */
  void removeEnded() {
    endedRows().forEach(this::removeTransfer);
  }

  private void updateRemoveEnded() {
    removeEnded.setVisible(endedRows().size() > 1);
  }

  private void updateTransfers() {
    boolean uploaded = false;
    boolean downloaded = false;
    boolean running = false;
    for (var node : rows.getChildren()) {
      if (!(node instanceof TransferRow row)) {
        continue;
      }
      if (row.update()) {
        uploaded |= row.transfer().direction() == Transfer.Direction.UPLOAD;
        downloaded |= row.transfer().direction() == Transfer.Direction.DOWNLOAD;
        if (row.transfer().progress().state() == Transfer.State.DONE) {
          var onDone = whenDone.remove(row.transfer());
          if (onDone != null) {
            onDone.accept(row);
          }
        }
      }
      running |= !row.transfer().progress().finished();
    }
    if (uploaded) {
      refresh();
    }
    if (downloaded && local != null) {
      local.refresh();
    }
    updateRemoveEnded();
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
      // The question about existing files must not keep the other application waiting,
      // nor open while the pointer is still held by the drag.
      DragRelease.afterDrop(event, () -> dropFiles(dropped));
    });
  }

  /**
   * Uploads files dragged from another application, or from the local files.
   */
  void dropFiles(List<Path> dropped) {
    upload(dropped);
  }

  // --- Helpers ---

  OperationLog log() {
    return log;
  }

  /**
   * Runs a request in order, and gives its result back on the JavaFX thread.
   */
  <T> void request(Request<T> request, Consumer<T> onResult, Consumer<String> onProblem) {
    message.setText("");
    try {
      requests.execute(() -> {
        try {
          var result = request.run(channel());
          answer(() -> onResult.accept(result));
        } catch (IOException | RuntimeException e) {
          LOG.debug("File request failed", e);
          var text = e.getMessage() == null ? tr("filesPane.failed") : e.getMessage();
          answer(() -> onProblem.accept(text));
        }
      });
    } catch (RejectedExecutionException _) {
      // The pane was closed.
    }
  }

  /**
   * Does something on the JavaFX thread, unless the pane was closed.
   */
  void answer(Runnable action) {
    Platform.runLater(() -> {
      if (!closed) {
        action.run();
      }
    });
  }

  /**
   * Opens the channel again if a problem closed it.
   */
  private RemoteFiles channel() throws IOException {
    var current = channel;
    if (current == null || !current.isOpen()) {
      current = log.get(tr("filesPane.openChannel"), "", source::open);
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

  /**
   * Shells report their folder as a path or as a {@code file:} URL.
   */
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
    return others > 0 ? text + "\n" + tr("filesPane.others", others) : text;
  }

  private static MenuItem item(String text, String id, Runnable action) {
    var item = new MenuItem(text);
    item.setId(id);
    item.setOnAction(_ -> action.run());
    return item;
  }
}
