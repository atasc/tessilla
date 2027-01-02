package app.tessilla.ui;

import app.tessilla.layout.LayoutNode;
import app.tessilla.layout.Layouts;
import app.tessilla.layout.PaneId;
import app.tessilla.layout.Side;
import app.tessilla.settings.ColorSettings;
import app.tessilla.settings.Command;
import app.tessilla.settings.Settings;
import app.tessilla.settings.TerminalColors;
import app.tessilla.terminal.Appearance;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.workspace.SavedWorkspace;
import app.tessilla.workspace.TabId;
import app.tessilla.workspace.TabState;
import app.tessilla.workspace.Workspace;
import io.github.vlaaad.ghosttyfx.Progress;
import javafx.css.PseudoClass;
import javafx.event.EventHandler;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.HeaderBar;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.stage.Window;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static app.tessilla.i18n.Texts.tr;

/**
 * The tabs and panes of a window. It keeps the current {@link Workspace}, shows it, and owns the
 * terminals: one is closed only when its pane leaves the workspace.
 */
public final class WorkspaceView extends BorderPane implements AutoCloseable {

  /**
   * How far from the corner of a new window is the point where a tab was dropped to open it.
   */
  private static final double NEW_WINDOW_GRIP = 40;
  /**
   * Nanoseconds between two notifications of a terminal on the desktop.
   */
  private static final long NOTICE_PAUSE = 10_000_000_000L;
  private static final Logger LOG = LoggerFactory.getLogger(WorkspaceView.class);
  private static final PseudoClass SELECTED_PAGE = PseudoClass.getPseudoClass("selected");

  /**
   * Shared by all windows, so panes and tabs keep their IDs when they move. Use on the JavaFX thread only.
   */
  private static long lastId;

  private final TerminalSession.Factory defaultFactory;
  private final Predicate<String> confirmation;
  private final Runnable onEmpty;

  private final Map<PaneId, PaneFrame> frames = new HashMap<>();
  private final LayoutArea area;
  private final TabBar tabBar;
  private final DragGesture drag;
  private final DragGhost ghost = new DragGhost();

  private final Shortcuts shortcuts = new Shortcuts();

  private final Map<Command, Button> buttons = new HashMap<>();

  private Appearance appearance;
  private ColorSettings colors = ColorSettings.DEFAULT;
  /**
   * Color schemes of the sessions that have their own, by the key of their factory.
   */
  private Map<String, TerminalColors> schemes = Map.of();
  private Workspace workspace = Workspace.EMPTY;
  private Runnable onChange = () -> {
  };
  private BiConsumer<String, String> desktopNotice = (_, _) -> {
  };
  /**
   * When the desktop last showed a notification of each terminal.
   */
  private final Map<PaneId, Long> lastNotices = new HashMap<>();
  private FileTools fileTools;
  /**
   * Null if there can be only one window.
   */
  private Windows windows;
  private TextPrompt textPrompt;
  private TabId previewed;
  private ContextMenu openMenu;
  /**
   * Whether the current click closed a menu, so nothing else may receive any part of it.
   */
  private boolean closingMenu;
  private boolean rendering;
  /**
   * Holds the tabs and the side panel, while there is one.
   */
  private final SplitPane split = new SplitPane();
  /**
   * The terminals, or the page shown in their place.
   */
  private final StackPane body;
  private final List<Page> pages = new ArrayList<>();
  /**
   * The page shown in place of the terminals, or null.
   */
  private Page shownPage;
  private Node side;
  /**
   * How much of the width the side panel takes, kept while it is hidden.
   */
  private double sideShare;

  /**
   * @param confirmation asks the user a question and returns whether to go on
   * @param onEmpty      called when no tab is left, which happens when the last one moves to
   *                     another window: closing it leaves a new terminal instead
   */
  public WorkspaceView(TerminalSession.Factory defaultFactory, Appearance appearance,
                       Predicate<String> confirmation, Runnable onEmpty) {
    this.defaultFactory = defaultFactory;
    this.appearance = appearance;
    this.confirmation = confirmation;
    this.onEmpty = onEmpty;

    area = new LayoutArea((path, index, delta) -> workspace.selected()
        .ifPresent(tab -> apply(workspace.resize(tab, path, index, delta))));
    tabBar = new TabBar(this::newTab, this::setUpHeader,
        (tab, name) -> {
          if (workspace.tabs().stream().anyMatch(state -> state.id().equals(tab))) {
            apply(workspace.rename(tab, name));
          }
        },
        this::render);
    drag = new DragGesture(area, tabBar, new DragHost());
    body = new StackPane(area);
    body.getStyleClass().add("workspace-body");

    getStyleClass().add("workspace");
    split.getStyleClass().add("workspace-split");
    getStylesheets().add(WorkspaceView.class.getResource("workspace.css").toExternalForm());
    setTop(tabBar);
    sceneProperty().flatMap(Scene::windowProperty).flatMap(Window::focusedProperty)
        .subscribe(_ -> clearSeenAlerts());
    setCenter(body);
    installMenuClosing();
    installDragFilters();
    installShortcuts();
  }

  /**
   * Says in the bar of the tabs that a newer version is out: a click opens its page, the cross
   * hides it.
   *
   * @param onDismiss runs when the user hides it, to hide it in the other windows too
   */
  public void showNewVersion(String version, String page, Runnable onDismiss) {
    var open = new Button(tr("tabBar.newVersion", version));
    open.setId("new-version");
    open.setGraphic(Icons.icon(FontAwesomeSolid.ARROW_CIRCLE_UP));
    open.setFocusTraversable(false);
    open.setMinWidth(USE_PREF_SIZE);
    var help = new Tooltip(tr("tabBar.newVersionHelp"));
    open.setTooltip(help);
    open.setOnAction(_ -> WebLinks.browse(page));
    var dismiss = new Button();
    dismiss.setId("dismiss-new-version");
    dismiss.setGraphic(Icons.icon(FontAwesomeSolid.TIMES));
    dismiss.setFocusTraversable(false);
    dismiss.setTooltip(new Tooltip(tr("tabBar.dismissVersion")));
    dismiss.setAccessibleText(tr("tabBar.dismissVersion"));
    dismiss.setOnAction(_ -> onDismiss.run());
    var notice = new HBox(open, dismiss);
    notice.getStyleClass().add("new-version");
    notice.setAlignment(Pos.CENTER_LEFT);
    notice.setMinWidth(USE_PREF_SIZE);
    tabBar.setNotice(notice);
  }

  public void hideNewVersion() {
    tabBar.setNotice(null);
  }

  /**
   * Adds a button beside the tabs for a command of the application.
   */
  public Button addCommand(Command command, Runnable action) {
    var button = tabBar.addButton(command.label(), action);
    buttons.put(command, button);
    shortcuts.register(command, () -> {
      if (!button.isDisabled()) {
        action.run();
      }
    });
    return button;
  }

  /**
   * Like {@link #addCommand}, but the button shows a symbol and its tooltip says what it does.
   */
  public Button addIconCommand(Command command, String symbol, Runnable action) {
    var button = addCommand(command, action);
    button.setText(symbol);
    button.setAccessibleText(command.label());
    return button;
  }

  /**
   * Like {@link #addCommand}, but the button shows an icon and its tooltip says what it does.
   */
  public Button addIconCommand(Command command, Ikon ikon, Runnable action) {
    var button = addCommand(command, action);
    button.setText("");
    button.setGraphic(Icons.icon(ikon));
    button.setAccessibleText(command.label());
    return button;
  }

  /**
   * Adds a button beside the tabs that shows a menu, like the list of the connections. The items
   * are asked for again every time it opens.
   */
  public Button addMenuButton(Ikon ikon, String text, Supplier<List<MenuItem>> items) {
    var button = new Button();
    button.setGraphic(Icons.icon(ikon));
    button.setTooltip(new Tooltip(text));
    button.setAccessibleText(text);
    button.setOnAction(_ -> showMenu(new ContextMenu(items.get().toArray(MenuItem[]::new)), button));
    tabBar.addBesideTabs(button);
    return button;
  }

  /**
   * Changes the icon of a command, like the vault that becomes locked or unlocked.
   */
  public void setCommandIcon(Command command, Ikon ikon) {
    var button = buttons.get(command);
    if (button != null) {
      button.setGraphic(Icons.icon(ikon));
    }
  }

  /**
   * Adds a command that only has a shortcut.
   */
  public void addShortcut(Command command, Runnable action) {
    shortcuts.register(command, action);
  }

  /**
   * Changes appearance and shortcuts, also for the open terminals. Call it after adding the commands.
   */
  public void apply(Settings settings) {
    appearance = Appearance.of(settings.fontFamily(), settings.fontSize(), settings.colors());
    colors = settings.colors();
    updateAppearance();
    shortcuts.setShortcuts(settings.shortcuts());
    buttons.forEach((command, button) -> {
      var shortcut = settings.shortcuts().get(command);
      boolean symbol = !button.getText().equals(command.label());
      var tooltip = Stream.of(symbol ? command.label() : "", shortcut == null ? "" : shortcut.label())
          .filter(text -> !text.isEmpty()).collect(Collectors.joining(" - "));
      button.setTooltip(tooltip.isEmpty() ? null : new Tooltip(tooltip));
    });
  }

  /**
   * Changes which sessions have their own color scheme, also for the open terminals.
   *
   * @param schemes schemes by the key of the sessions; the other ones use the scheme of the settings
   */
  public void setSchemes(Map<String, TerminalColors> schemes) {
    if (!schemes.equals(this.schemes)) {
      this.schemes = Map.copyOf(schemes);
      updateAppearance();
    }
  }

  private void updateAppearance() {
    frames.values().forEach(frame -> frame.terminal().setAppearance(appearanceOf(frame.factory())));
  }

  private Appearance appearanceOf(TerminalSession.Factory factory) {
    var scheme = schemes.get(factory.key());
    return scheme == null ? appearance : appearance.withColors(colors.withScheme(scheme));
  }

  /**
   * Lets the panes of remote sessions show their files and their ports.
   */
  public void setFileTools(FileTools tools) {
    fileTools = tools;
  }

  private void toggleFiles(PaneId pane) {
    if (fileTools != null) {
      frames.get(pane).terminal().toggleFiles(fileTools);
    }
  }

  private void toggleFileManager(PaneId pane) {
    if (fileTools != null) {
      frames.get(pane).terminal().toggleFileManager(fileTools);
    }
  }

  private void toggleForwards(PaneId pane) {
    if (fileTools != null) {
      frames.get(pane).terminal().toggleForwards(fileTools);
    }
  }

  /**
   * Lets panes and tabs move to other windows.
   */
  public void setWindows(Windows newWindows) {
    windows = newWindows;
  }

  /**
   * Asks the user for one line of text, like the command to run in the terminals of a tab.
   */
  @FunctionalInterface
  public interface TextPrompt {

    /**
     * @return what the user wrote, or empty if they gave up
     */
    Optional<String> ask(String title, String explanation);
  }

  /**
   * Without it, the commands that need an answer from the user do nothing.
   */
  public void setTextPrompt(TextPrompt prompt) {
    textPrompt = prompt;
  }

  /**
   * Asks for a command and types it in every terminal of the tab the user is looking at. The ones
   * whose session has ended are left alone, and the keyboard does not move.
   */
  public void runOnAllTerminals() {
    var terminals = openTerminals();
    if (textPrompt == null || terminals.size() < 2) {
      return;
    }
    textPrompt.ask(Command.RUN_ON_ALL.label(), tr("workspaceView.runOnAllHelp", terminals.size()))
        .ifPresent(command -> terminals.forEach(terminal -> terminal.sendCommand(command)));
  }

  /**
   * The terminals of the tab that is shown which would take a command now.
   */
  private List<TerminalPane> openTerminals() {
    return shownTab().map(workspace::tab).stream()
        .flatMap(tab -> tab.root().panes())
        .map(frames::get).map(PaneFrame::terminal)
        .filter(TerminalPane::acceptsCommand).toList();
  }

  /**
   * Calls {@code action} after each change of tabs, panes or focus.
   */
  public void setOnChange(Runnable action) {
    onChange = action;
  }

  /**
   * The current arrangement, with the key of each session.
   */
  public SavedWorkspace save() {
    return SavedWorkspace.of(workspace, pane -> frames.get(pane).factory().key());
  }

  /**
   * Opens a saved arrangement with new sessions. Its tabs come after the one that is shown, and the
   * one that was selected when it was saved is shown.
   *
   * @param sessions creates a session from its key
   * @throws IllegalArgumentException if the arrangement or a key is not valid; nothing is opened
   */
  public void restore(SavedWorkspace saved, Function<String, TerminalSession.Factory> sessions) {
    var factories = new LinkedHashMap<PaneId, TerminalSession.Factory>();
    var restored = saved.restore(new SavedWorkspace.Panes() {
      @Override
      public PaneId newPane(String session) {
        var pane = new PaneId(++lastId);
        factories.put(pane, sessions.apply(session));
        return pane;
      }

      @Override
      public TabId newTab() {
        return new TabId(++lastId);
      }
    });
    // Sessions start here, after everything has been checked.
    factories.forEach(this::createFrame);
    if (workspace.tabs().isEmpty()) {
      if (!restored.tabs().isEmpty()) {
        apply(restored);
      }
      return;
    }
    var added = workspace;
    for (var tab : restored.tabs()) {
      added = added.addTab(tab);
    }
    apply(restored.selected().map(added::select).orElse(added));
  }

  public Workspace workspace() {
    return workspace;
  }

  public void newTab() {
    openTab(defaultFactory);
  }

  /**
   * Opens a session of the given kind in a new tab.
   */
  public TabId openTab(TerminalSession.Factory factory) {
    var pane = createPane(factory);
    var tab = new TabId(++lastId);
    apply(workspace.addTab(tab, pane));
    return tab;
  }

  /**
   * Closes a tab if it is still open, without asking.
   */
  public void dropTab(TabId tab) {
    if (workspace.tabs().stream().anyMatch(state -> state.id().equals(tab))) {
      apply(workspace.closeTab(tab));
    }
  }

  /**
   * Opens a tab for each session. All of them start at once; the first one is shown.
   */
  public void openTabs(List<TerminalSession.Factory> factories) {
    var changed = workspace;
    var opened = new ArrayList<TabId>();
    for (var factory : factories) {
      var tab = new TabId(++lastId);
      changed = changed.addTab(tab, createPane(factory));
      opened.add(tab);
    }
    if (!opened.isEmpty()) {
      apply(changed.select(opened.getFirst()));
    }
  }

  /**
   * Like {@link #openTab}, and shows the local and the remote files once connected.
   */
  public TabId openFiles(TerminalSession.Factory factory) {
    var tab = openTab(factory);
    if (fileTools != null) {
      onFocused(pane -> frames.get(pane).terminal().showFileManagerWhenReady(fileTools));
    }
    return tab;
  }

  /**
   * Opens a new session of the same kind beside a pane.
   */
  public void split(PaneId pane, Side side) {
    split(pane, side, frames.get(pane).factory());
  }

  /**
   * Opens a session of the given kind beside a pane.
   */
  PaneId split(PaneId pane, Side side, TerminalSession.Factory factory) {
    var added = createPane(factory);
    apply(workspace.splitPane(pane, side, added));
    return added;
  }

  /**
   * Shows the tab of a pane and gives it the keyboard, as a click would.
   */
  void focusPane(PaneId pane) {
    apply(workspace.select(workspace.tabOf(pane).id()).focus(pane));
    frames.get(pane).terminal().requestFocus();
  }

  /**
   * Shows a tab and gives the keyboard to its pane in use, even from the side panel.
   */
  public void focusTab(TabId tab) {
    focusPane(workspace.tab(tab).focused());
  }

  /**
   * Gives a tab a name of its own; an empty one gives it back the title of its terminal.
   */
  void renameTab(TabId tab, String name) {
    apply(workspace.rename(tab, name));
  }

  public void closePane(PaneId pane) {
    if (!frames.get(pane).terminal().busy()
        || confirmation.test(tr("workspaceView.confirmClosePane"))) {
      apply(withTerminal(workspace.closePane(pane)));
    }
  }

  public void closeTab(TabId tab) {
    long busy = countBusy(workspace.tab(tab).root().panes());
    if (busy == 0 || confirmation.test(tr("workspaceView.confirmCloseTab", busy))) {
      apply(withTerminal(workspace.closeTab(tab)));
    }
  }

  /**
   * Keeps the window open: closing the last tab leaves a new local terminal, so the user does not
   * lose the window by closing what is in it.
   */
  private Workspace withTerminal(Workspace next) {
    return next.tabs().isEmpty() ? next.addTab(new TabId(++lastId), createPane(defaultFactory)) : next;
  }

  /**
   * Closes several tabs, asking once if that would interrupt a program. {@code kept} stays selected,
   * if it is still open.
   */
  void closeTabs(List<TabId> tabs, TabId kept) {
    if (tabs.isEmpty()) {
      return;
    }
    long busy = countBusy(tabs.stream().flatMap(tab -> workspace.tab(tab).root().panes()));
    if (busy > 0 && !confirmation.test(tr("workspaceView.confirmCloseTabs", tabs.size(), busy))) {
      return;
    }
    var changed = workspace;
    for (var tab : tabs) {
      changed = changed.closeTab(tab);
    }
    if (kept != null && changed.tabs().stream().anyMatch(state -> state.id().equals(kept))) {
      changed = changed.select(kept);
    }
    apply(withTerminal(changed));
  }

  /**
   * Asks for confirmation if closing the window would interrupt a program.
   */
  public boolean confirmClose() {
    long busy = countBusy(workspace.panes());
    return busy == 0 || confirmation.test(tr("workspaceView.confirmCloseWindow", busy));
  }

  /**
   * Number of panes where closing would interrupt something.
   */
  public long countBusy() {
    return countBusy(workspace.panes());
  }

  /**
   * Closes every session without asking.
   */
  @Override
  public void close() {
    drag.reset();
    List.copyOf(pages).forEach(Page::close);
    frames.values().forEach(frame -> frame.terminal().close());
  }

  // --- Pages ---

  /**
   * A tab that shows a page of the application, like the settings, in place of the terminals. It is
   * not saved with the layout, and stays in its window.
   */
  public final class Page {

    private final Node content;
    private final Runnable onClosed;
    private final HBox header = new HBox();
    private final Label title = new Label();
    private final Button close = new Button("×");

    private Page(String text, Node content, Runnable onClosed) {
      this.content = content;
      this.onClosed = onClosed;
      title.setText(text);
      title.setMaxWidth(Double.MAX_VALUE);
      title.setMinWidth(0);
      HBox.setHgrow(title, Priority.ALWAYS);
      close.setFocusTraversable(false);
      close.setMinWidth(USE_PREF_SIZE);
      close.setAccessibleText(tr("tabBar.closeTab"));
      close.setOnAction(_ -> close());
      header.getChildren().addAll(title, close);
      header.getStyleClass().addAll("tab-header", "page-header");
      header.setAlignment(Pos.CENTER_LEFT);
      header.addEventHandler(MouseEvent.MOUSE_CLICKED, event -> {
        if (event.isStillSincePress() && event.getButton() == MouseButton.MIDDLE) {
          close();
        } else if (event.isStillSincePress() && event.getButton() == MouseButton.PRIMARY) {
          show();
        }
      });
    }

    /**
     * Shows the page in place of the terminals.
     */
    public void show() {
      if (pages.contains(this)) {
        shownPage = this;
        render();
      }
    }

    /**
     * Removes the tab, if it is still open, and then runs what was given when it opened.
     */
    public void close() {
      if (!pages.remove(this)) {
        return;
      }
      if (shownPage == this) {
        shownPage = null;
      }
      render();
      onClosed.run();
    }

    public boolean isOpen() {
      return pages.contains(this);
    }

    public boolean isShown() {
      return shownPage == this;
    }

    Node header() {
      return header;
    }
  }

  /**
   * Opens a page in a tab of its own, after the others, and shows it.
   *
   * @param onClosed runs when the tab closes, also with the window
   */
  public Page openPage(String title, Node content, Runnable onClosed) {
    var page = new Page(title, content, onClosed);
    pages.add(page);
    page.show();
    return page;
  }

  /**
   * The page shown in place of the terminals, if any.
   */
  public Optional<Page> shownPage() {
    return Optional.ofNullable(shownPage);
  }

  /**
   * Shows the terminals again in place of a page.
   */
  private void showTerminals() {
    if (shownPage != null) {
      shownPage = null;
      render();
    }
  }

  /**
   * Shows a panel at the right of the tabs, like the conversation with Claude, or none with null.
   */
  public void setSidePanel(Node panel) {
    if (panel == side) {
      return;
    }
    if (side != null && split.getDividers().size() == 1) {
      sideShare = 1 - split.getDividerPositions()[0];
    }
    side = panel;
    setCenter(null);
    split.getItems().clear();
    if (panel == null) {
      setCenter(body);
      return;
    }
    split.getItems().setAll(body, panel);
    SplitPane.setResizableWithParent(panel, false);
    setCenter(split);
    double width = getWidth();
    double share = sideShare > 0 ? sideShare
        : width > 0 ? Math.min(0.5, panel.prefWidth(-1) / width) : 0.35;
    split.setDividerPositions(1 - share);
  }

  public Optional<Node> sidePanel() {
    return Optional.ofNullable(side);
  }

  /**
   * The title of the terminal the user is looking at.
   */
  public Optional<String> focusedTitle() {
    return shownTab().map(workspace::tab).map(tab -> frames.get(tab.focused())).map(PaneFrame::title);
  }

  PaneFrame frame(PaneId pane) {
    return frames.get(pane);
  }

  LayoutArea area() {
    return area;
  }

  TabBar tabBar() {
    return tabBar;
  }

  Optional<TabId> shownTab() {
    return previewed == null ? workspace.selected() : Optional.of(previewed);
  }

  void apply(Workspace next) {
    apply(next, frame -> frame.terminal().close());
  }

  /**
   * @param onRemoved decides what happens to the terminals of the panes that leave the workspace
   */
  private void apply(Workspace next, Consumer<PaneFrame> onRemoved) {
    if (next == workspace) {
      return;
    }
    if (!next.selected().equals(workspace.selected()) || next.tabs().size() > workspace.tabs().size()) {
      // A tab chosen or opened is shown, also over a page.
      shownPage = null;
    }
    workspace = next;
    render();
    removeFrames(onRemoved);
    onChange.run();
    if (workspace.tabs().isEmpty()) {
      onEmpty.run();
    }
  }

  private void render() {
    // Hiding nodes can make JavaFX move the focus: those changes do not come from the user.
    rendering = true;
    try {
      var shown = shownTab().map(workspace::tab);
      area.show(shown.map(TabState::visibleRoot).orElse(null));
      // While a tab is dragged over the bar, its terminals are shown.
      var page = previewed == null ? shownPage : null;
      area.setVisible(page == null);
      body.getChildren().setAll(page == null ? List.of(area) : List.of(area, page.content));
      frames.forEach((pane, frame) ->
          frame.setActive(shown.map(tab -> tab.focused().equals(pane)).orElse(false)));
      clearSeenAlerts();
      updateTabs();
      // Typing in the side panel goes on, whatever the terminals do.
      if (page == null && previewed == null && !tabBar.isEditing() && (side == null || !Focus.isInside(side))) {
        shown.map(tab -> frames.get(tab.focused()).terminal())
            .filter(terminal -> !Focus.isInside(terminal))
            .ifPresent(TerminalPane::requestFocus);
      }
    } finally {
      rendering = false;
    }
  }

  private void updateTabs() {
    var page = previewed == null ? shownPage : null;
    tabBar.update(workspace.tabs(), page == null ? shownTab() : Optional.empty(), this::titleOf,
        this::alertOf, this::progressOf);
    for (var each : pages) {
      each.header.pseudoClassStateChanged(SELECTED_PAGE, each == page);
    }
    tabBar.setPages(pages.stream().map(Page::header).toList());
  }

  private String titleOf(TabState tab) {
    var title = tab.name().isEmpty() ? frames.get(tab.focused()).title() : tab.name();
    long count = tab.root().panes().count();
    return count > 1 ? title + " (" + count + ")" : title;
  }

  /**
   * What the programs of a tab said to call the user, one for each line, or an empty string.
   */
  private String alertOf(TabState tab) {
    boolean several = tab.root().panes().count() > 1;
    return tab.root().panes().map(frames::get)
        .filter(frame -> !frame.terminal().alertProperty().get().isEmpty())
        .map(frame -> (several ? frame.title() + ": " : "") + frame.terminal().alertProperty().get())
        .collect(Collectors.joining("\n"));
  }

  /**
   * The progress of the active pane of a tab, or of the first one that has it, or null.
   */
  private Progress progressOf(TabState tab) {
    return Stream.concat(Stream.of(tab.focused()), tab.root().panes())
        .map(pane -> frames.get(pane).terminal().progressProperty().get())
        .filter(Objects::nonNull).findFirst().orElse(null);
  }

  /**
   * Changes what shows a notification on the desktop, given its title and its text. At first, nothing.
   */
  public void setDesktopNotice(BiConsumer<String, String> action) {
    desktopNotice = action;
  }

  /**
   * While another application is in use, the mark on the tab may be out of sight. A program that
   * insists does not fill the desktop: one notification for each terminal in a while.
   */
  private void onNotification(PaneId pane, String text) {
    if (!frames.containsKey(pane) || Window.getWindows().stream().anyMatch(Window::isFocused)) {
      return;
    }
    long now = System.nanoTime();
    var last = lastNotices.get(pane);
    if (last == null || now - last > NOTICE_PAUSE) {
      lastNotices.put(pane, now);
      desktopNotice.accept(frames.get(pane).title(), text);
    }
  }

  private void onAlert(PaneId pane) {
    clearSeenAlerts();
    if (frames.containsKey(pane)) {
      updateTabs();
    }
  }

  /**
   * A call is for who is looking elsewhere: another tab, a page or another window. A tab shown only
   * while something is dragged over it does not count.
   */
  private void clearSeenAlerts() {
    var window = getScene() == null ? null : getScene().getWindow();
    if (window == null || !window.isFocused() || shownPage != null || previewed != null) {
      return;
    }
    workspace.selectedTab().stream().flatMap(tab -> tab.visibleRoot().panes())
        .map(frames::get).filter(Objects::nonNull).forEach(frame -> frame.terminal().clearAlert());
  }

  private PaneId createPane(TerminalSession.Factory factory) {
    var pane = new PaneId(++lastId);
    createFrame(pane, factory);
    return pane;
  }

  private void createFrame(PaneId pane, TerminalSession.Factory factory) {
    var terminal = new TerminalPane(factory, appearanceOf(factory), () -> closePane(pane));
    addFrame(pane, factory, terminal);
    if (factory.filesOnly() && fileTools != null) {
      // There is no terminal to show in their place.
      terminal.showFileManagerWhenReady(fileTools);
    }
  }

  private void addFrame(PaneId pane, TerminalSession.Factory factory, TerminalPane terminal) {
    var frame = new PaneFrame(pane, factory, terminal, this::updateTabs, () -> onAlert(pane), this::updateTabs,
        new PaneFrame.Actions(() -> toggleFiles(pane), () -> toggleForwards(pane),
            () -> toggleFileManager(pane)));
    frames.put(pane, frame);
    area.add(frame);

    frame.focusWithinProperty().subscribe((_, focused) -> {
      if (focused && !rendering && previewed == null && frames.containsKey(pane)) {
        apply(workspace.focus(pane));
      }
    });
    terminal.setOnNotification(text -> onNotification(pane, text));
    terminal.setOnMenuRequest(event ->
        showMenu(terminalMenu(pane), terminal, event.getScreenX(), event.getScreenY()));
    frame.menuButton().setOnAction(_ ->
        showMenu(paneMenu(pane), frame.menuButton()));
    frame.header().setOnContextMenuRequested(event -> {
      showMenu(paneMenu(pane), frame.header(), event.getScreenX(), event.getScreenY());
      event.consume();
    });
    frame.header().addEventHandler(MouseEvent.MOUSE_CLICKED, event -> {
      if (event.getButton() == MouseButton.PRIMARY && event.isStillSincePress()) {
        apply(event.getClickCount() == 2 ? workspace.toggleMaximized(pane) : workspace.focus(pane));
        frame.terminal().requestFocus();
      }
    });
    drag.install(frame.header(), new DragGesture.PaneSource(pane));
  }

  private void removeFrames(Consumer<PaneFrame> onRemoved) {
    var open = new HashSet<>(workspace.panes().toList());
    var closed = frames.keySet().stream().filter(pane -> !open.contains(pane)).toList();
    for (var pane : closed) {
      var frame = frames.remove(pane);
      lastNotices.remove(pane);
      onRemoved.accept(frame);
      frame.release();
      area.remove(frame);
    }
  }

  // --- Other windows ---

  /**
   * Takes a pane out of this window. If it was the last one, the window closes.
   */
  private DetachedTab detachPane(PaneId pane) {
    var alone = Workspace.EMPTY.addTab(new TabId(++lastId), pane);
    return detach(alone.tabs().getFirst(), workspace.closePane(pane));
  }

  private DetachedTab detachTab(TabId tab) {
    return detach(workspace.tab(tab), workspace.closeTab(tab));
  }

  private DetachedTab detach(TabState tab, Workspace remaining) {
    var panes = new HashMap<PaneId, DetachedTab.Pane>();
    apply(remaining, frame ->
        panes.put(frame.paneId(), new DetachedTab.Pane(frame.factory(), frame.terminal())));
    return new DetachedTab(tab, panes);
  }

  /**
   * Adds a tab from another window, after the selected one.
   */
  void attach(DetachedTab detached) {
    detached.panes().forEach((pane, moved) -> {
      // From now on, the terminal belongs to this window.
      moved.terminal().setOnCloseRequest(() -> closePane(pane));
      moved.terminal().setAppearance(appearanceOf(moved.factory()));
      addFrame(pane, moved.factory(), moved.terminal());
    });
    apply(workspace.addTab(detached.tab()));
  }

  /**
   * Whether moving a pane or a tab to a new window would only replace this one.
   */
  private boolean isOnly(Stream<PaneId> panes) {
    return panes.count() == workspace.panes().count();
  }

  void movePaneToNewWindow(PaneId pane) {
    if (windows != null && !isOnly(Stream.of(pane))) {
      // Opened first, so there is always a window.
      moveTo(windows.open(), () -> detachPane(pane));
    }
  }

  void moveTabToNewWindow(TabId tab) {
    if (windows != null && !isOnly(workspace.tab(tab).root().panes())) {
      moveTo(windows.open(), () -> detachTab(tab));
    }
  }

  private void moveTo(WorkspaceView target, Supplier<DetachedTab> detach) {
    drag.reset();
    target.attach(detach.get());
    windows.show(target);
  }

  /**
   * Whether a point of the screen is on this window.
   */
  boolean isOnWindow(double screenX, double screenY) {
    var window = getScene() == null ? null : getScene().getWindow();
    return window != null && window.isShowing()
        && !(window instanceof javafx.stage.Stage stage && stage.isIconified())
        && screenX >= window.getX() && screenX < window.getX() + window.getWidth()
        && screenY >= window.getY() && screenY < window.getY() + window.getHeight();
  }

  /**
   * Out of every window, where the release opens a new one, the ghost of the pane or the tab
   * follows the pointer.
   */
  private void showGhost(DragGesture.Source source, boolean nowhere, double screenX, double screenY) {
    String text = switch (source) {
      case DragGesture.PaneSource(var pane) when !isOnly(Stream.of(pane)) -> frames.get(pane).title();
      case DragGesture.TabSource(var tab) when !isOnly(workspace.tab(tab).root().panes()) ->
          titleOf(workspace.tab(tab));
      case null, default -> null;
    };
    if (nowhere && text != null) {
      ghost.show(this, text, screenX, screenY);
    } else {
      ghost.hide();
    }
  }

  /**
   * The other window at a point of the screen.
   */
  private Optional<WorkspaceView> windowAt(double screenX, double screenY) {
    if (windows == null) {
      return Optional.empty();
    }
    return windows.others(this).stream().map(Windows.Destination::workspace)
        .filter(other -> other.isOnWindow(screenX, screenY))
        .findFirst();
  }

  /**
   * Puts the bar of the tabs in place of the title bar of the system, for a window with the style
   * {@link javafx.stage.StageStyle#EXTENDED}: the buttons of the window go at its right, and its
   * empty space moves the window. Call it before the window is shown.
   */
  public void placeTabsInTitleBar() {
    var header = new HeaderBar();
    header.getStyleClass().add("title-tab-bar");
    tabBar.setMaxWidth(Double.MAX_VALUE);
    tabBar.moveWindowFromEmptySpace();
    header.setCenter(tabBar);
    HeaderBar.setAlignment(tabBar, Pos.CENTER_LEFT);
    setTop(header);
    // The buttons of the window follow the color of the bar, which comes from the terminal scheme
    // and may be dark in the light theme: otherwise they could hardly be seen.
    Runnable buttonColors = () -> {
      var background = header.getBackground();
      if (header.getScene() != null && header.getScene().getWindow() instanceof javafx.stage.Stage stage
          && background != null && !background.getFills().isEmpty()
          && background.getFills().getFirst().getFill() instanceof javafx.scene.paint.Color color) {
        HeaderBar.setSystemColorScheme(stage, color.getBrightness() < 0.5
            ? javafx.application.ColorScheme.DARK : javafx.application.ColorScheme.LIGHT);
      }
    };
    header.backgroundProperty().subscribe(buttonColors);
    header.sceneProperty().flatMap(Scene::windowProperty).subscribe(_ -> buttonColors.run());
  }

  /**
   * Shows where a pane or a tab dragged from another window would go, as if it were dragged in
   * this window: beside a pane, into a tab, or in a gap between the tabs.
   *
   * @return where it would go, or null for after the selected tab
   */
  DragGesture.Target showIncoming(DragGesture.Source source, double screenX, double screenY) {
    var scene = getScene();
    return drag.showIncoming(source,
        screenX - scene.getWindow().getX() - scene.getX(),
        screenY - scene.getWindow().getY() - scene.getY());
  }

  void hideIncoming() {
    drag.reset();
  }

  /**
   * Adds a pane or a tab from another window, then moves it where it was dropped.
   */
  private void receive(DetachedTab detached, DragGesture.Source source, DragGesture.Target target) {
    attach(detached);
    if (target != null) {
      // Here, the pane keeps its ID, but a tab is the one that has just been added.
      var arrived = source instanceof DragGesture.TabSource
          ? new DragGesture.TabSource(detached.tab().id())
          : source;
      new DragHost().drop(arrived, target);
    }
  }

  private void dropOutside(DragGesture.Source source, double screenX, double screenY) {
    if (windows == null) {
      return;
    }
    Supplier<DetachedTab> detach;
    Stream<PaneId> panes;
    switch (source) {
      case DragGesture.PaneSource(var pane) -> {
        detach = () -> detachPane(pane);
        panes = Stream.of(pane);
      }
      case DragGesture.TabSource(var tab) -> {
        detach = () -> detachTab(tab);
        panes = workspace.tab(tab).root().panes();
      }
    }
    var other = windowAt(screenX, screenY);
    if (other.isPresent()) {
      var target = other.get();
      var where = target.showIncoming(source, screenX, screenY);
      target.hideIncoming();
      drag.reset();
      target.receive(detach.get(), source, where);
      windows.show(target);
    } else if (!isOnly(panes)) {
      // Opened where the button was released, as if the tab had been carried there.
      var opened = windows.open();
      moveTo(opened, detach);
      var window = opened.getScene().getWindow();
      window.setX(screenX - NEW_WINDOW_GRIP);
      window.setY(screenY - NEW_WINDOW_GRIP);
    }
  }

  private Menu windowMenu(Stream<PaneId> panes, Runnable toNewWindow, Supplier<DetachedTab> detach) {
    var menu = new Menu(tr("workspaceView.moveToWindow"));
    var toNew = item(tr("workspaceView.newWindow"), toNewWindow);
    toNew.setDisable(windows == null || isOnly(panes));
    menu.getItems().add(toNew);
    if (windows != null) {
      for (var other : windows.others(this)) {
        menu.getItems().add(item(other.name(), () -> {
          // The other window may have closed while the menu was open.
          if (windows.others(this).stream().anyMatch(open -> open.workspace() == other.workspace())) {
            moveTo(other.workspace(), detach);
          }
        }));
      }
    }
    menu.setDisable(menu.getItems().stream().allMatch(MenuItem::isDisable));
    return menu;
  }

  /**
   * Short text that identifies this window in the menus of the others.
   */
  public String title() {
    return workspace.selectedTab().map(this::titleOf).orElse("Tessilla");
  }

  private long countBusy(Stream<PaneId> panes) {
    return panes.filter(pane -> frames.get(pane).terminal().busy()).count();
  }

  private void setUpHeader(TabBar.Header header) {
    var tab = header.tabId();
    header.closeButton().setOnAction(_ -> closeTab(tab));
    header.setOnContextMenuRequested(event -> {
      showMenu(tabMenu(tab), header, event.getScreenX(), event.getScreenY());
      event.consume();
    });
    header.addEventHandler(MouseEvent.MOUSE_CLICKED, event -> {
      if (!event.isStillSincePress() || tabBar.isEditing()) {
        return;
      }
      if (event.getButton() == MouseButton.MIDDLE) {
        closeTab(tab);
      } else if (event.getButton() == MouseButton.PRIMARY) {
        showTerminals();
        apply(workspace.select(tab));
        if (event.getClickCount() == 2) {
          rename(tab);
        }
      }
    });
    drag.install(header, new DragGesture.TabSource(tab));
  }

  private void rename(TabId tab) {
    tabBar.startRename(tab, workspace.tab(tab).name());
  }

  // --- Menus: every move that can be done by dragging is also available here ---

  ContextMenu paneMenu(PaneId pane) {
    var tab = workspace.tabOf(pane);
    boolean alone = tab.root() instanceof LayoutNode.Leaf;

    var swap = new Menu(tr("workspaceView.swap"));
    for (var side : Side.values()) {
      Layouts.neighbor(tab.root(), pane, side).ifPresent(other ->
          swap.getItems().add(item(name(side), () -> apply(workspace.swapPanes(pane, other)))));
    }
    swap.setDisable(swap.getItems().isEmpty());

    var move = new Menu(tr("workspaceView.moveTo"));
    var toNewTab = item(tr("workspaceView.newTab"), () -> moveToNewTab(pane));
    toNewTab.setDisable(alone);
    move.getItems().add(toNewTab);
    for (var other : workspace.tabs()) {
      if (!other.id().equals(tab.id())) {
        move.getItems().add(item(titleOf(other), () -> moveIntoTab(pane, other.id())));
      }
    }

    var maximize = item(tab.maximized() ? tr("workspaceView.restore") : tr("workspaceView.maximize"),
        () -> apply(workspace.toggleMaximized(pane)));
    maximize.setDisable(alone);

    var files = item(tr("workspaceView.files"), () -> toggleFiles(pane));
    files.setDisable(fileTools == null || !frames.get(pane).terminal().hasFiles());

    var forwards = item(tr("workspaceView.forwards"), () -> toggleForwards(pane));
    forwards.setDisable(fileTools == null || !frames.get(pane).terminal().hasForwards());

    var manager = item(tr("workspaceView.fileManager"), () -> toggleFileManager(pane));
    manager.disableProperty().bind(files.disableProperty());

    return new ContextMenu(
        files, forwards, manager,
        new SeparatorMenuItem(),
        item(tr("workspaceView.splitRight"), () -> split(pane, Side.RIGHT)),
        item(tr("workspaceView.splitDown"), () -> split(pane, Side.BOTTOM)),
        item(tr("workspaceView.splitLeft"), () -> split(pane, Side.LEFT)),
        item(tr("workspaceView.splitUp"), () -> split(pane, Side.TOP)),
        new SeparatorMenuItem(),
        maximize, swap, move,
        windowMenu(Stream.of(pane), () -> movePaneToNewWindow(pane), () -> detachPane(pane)),
        new SeparatorMenuItem(),
        item(tr("workspaceView.closePane"), () -> closePane(pane)));
  }

  /**
   * Menu for a right click inside a terminal: only what is used most often.
   */
  ContextMenu terminalMenu(PaneId pane) {
    var terminal = frames.get(pane).terminal();
    var copy = item(Command.COPY.label(), terminal::copy);
    copy.setDisable(!terminal.canCopy());
    var paste = item(Command.PASTE.label(), terminal::paste);
    paste.setDisable(!terminal.canPaste());

    var split = new Menu(tr("workspaceView.split"));
    for (var side : List.of(Side.RIGHT, Side.BOTTOM, Side.LEFT, Side.TOP)) {
      split.getItems().add(item(splitName(side), () -> split(pane, side)));
    }

    var menu = new ContextMenu(copy, paste, new SeparatorMenuItem());
    terminal.hoveredLink().ifPresent(link -> {
      var open = item(tr("workspaceView.openLink"), () -> terminal.openLink(link));
      open.setDisable(!TerminalPane.isWebAddress(link));
      var copyLink = item(tr("workspaceView.copyLink"), () -> TerminalPane.copyText(link));
      menu.getItems().addAll(0, List.of(open, copyLink, new SeparatorMenuItem()));
    });
    if (terminal.canReconnect()) {
      var disconnect = item(tr("workspaceView.disconnect"), terminal::disconnect);
      disconnect.setDisable(!terminal.canDisconnect());
      menu.getItems().addAll(disconnect, item(tr("workspaceView.reconnect"), terminal::reconnect),
          new SeparatorMenuItem());
    }
    var everywhere = item(tr("workspaceView.runOnAll"), this::runOnAllTerminals);
    everywhere.setDisable(textPrompt == null || openTerminals().size() < 2);
    var save = item(tr("workspaceView.saveOutput"), () -> saveOutput(pane));
    save.setDisable(fileTools == null);
    menu.getItems().addAll(
        item(tr("workspaceView.newTerminal"), this::newTab),
        everywhere,
        save,
        new SeparatorMenuItem(),
        item(tr("common.close"), () -> closePane(pane)),
        split);
    return menu;
  }

  /**
   * Saves in a file everything the terminal shows, the lines that scrolled away included.
   */
  void saveOutput(PaneId pane) {
    var frame = frames.get(pane);
    // Read before the dialog: the program can go on writing while the user chooses.
    var text = frame.terminal().contents();
    var dialogs = fileTools.dialogs();
    dialogs.chooseOutputFile(outputFileName(frame.title(), LocalDateTime.now())).ifPresent(file -> {
      try {
        Files.writeString(file, output(text));
      } catch (IOException | RuntimeException e) {
        LOG.warn("Could not save the output of a terminal to {}", file, e);
        dialogs.showText(tr("workspaceView.saveOutputFailed"),
            file + "\n\n" + (e.getMessage() == null ? e.toString() : e.getMessage()));
      }
    });
  }

  /**
   * The name of the terminal and the time, with no characters that some systems refuse in names.
   */
  static String outputFileName(String title, LocalDateTime time) {
    var name = title.replaceAll("[^\\p{L}\\p{N}._@-]+", "_").replaceAll("^[_.]+|_+$", "");
    if (name.length() > 60) {
      name = name.substring(0, 60);
    }
    return (name.isEmpty() ? "output" : name) + "-"
        + time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss")) + ".txt";
  }

  /**
   * The text as a file: without the spaces that fill the lines and the empty rows below the last one.
   */
  static String output(String text) {
    var lines = text.lines().map(String::stripTrailing).toList();
    int end = lines.size();
    while (end > 0 && lines.get(end - 1).isEmpty()) {
      end--;
    }
    return end == 0 ? "" : String.join("\n", lines.subList(0, end)) + "\n";
  }

  ContextMenu tabMenu(TabId tab) {
    int index = workspace.tabs().indexOf(workspace.tab(tab));
    var left = item(tr("workspaceView.moveLeft"), () -> moveTab(tab, -1));
    left.setDisable(index == 0);
    var right = item(tr("workspaceView.moveRight"), () -> moveTab(tab, 1));
    right.setDisable(index == workspace.tabs().size() - 1);

    var merge = new Menu(tr("workspaceView.merge"));
    for (var other : workspace.tabs()) {
      if (!other.id().equals(tab)) {
        merge.getItems().add(item(titleOf(other), () ->
            apply(workspace.mergeTab(tab, workspace.tab(other.id()).focused(), Side.RIGHT))));
      }
    }
    merge.setDisable(merge.getItems().isEmpty());

    var ids = workspace.tabs().stream().map(TabState::id).toList();
    var others = ids.stream().filter(id -> !id.equals(tab)).toList();
    var toLeft = ids.subList(0, index);
    var toRight = ids.subList(index + 1, ids.size());
    return new ContextMenu(
        item(tr("workspaceView.rename"), () -> rename(tab)),
        left, right, merge,
        windowMenu(workspace.tab(tab).root().panes(), () -> moveTabToNewWindow(tab), () -> detachTab(tab)),
        new SeparatorMenuItem(),
        item(tr("workspaceView.closeTab"), () -> closeTab(tab)),
        closeItem(tr("workspaceView.closeOtherTabs"), others, tab),
        closeItem(tr("workspaceView.closeTabsToRight"), toRight, tab),
        closeItem(tr("workspaceView.closeTabsToLeft"), toLeft, tab),
        closeItem(tr("workspaceView.closeAllTabs"), ids, null));
  }

  private MenuItem closeItem(String text, List<TabId> tabs, TabId kept) {
    var item = item(text, () -> closeTabs(tabs, kept));
    item.setDisable(tabs.isEmpty());
    return item;
  }

  private static String name(Side side) {
    return switch (side) {
      case LEFT -> tr("workspaceView.left");
      case RIGHT -> tr("workspaceView.right");
      case TOP -> tr("workspaceView.above");
      case BOTTOM -> tr("workspaceView.below");
    };
  }

  /**
   * Same words and order as the "Split right/down/left/up" items of the pane menu.
   */
  private static String splitName(Side side) {
    return switch (side) {
      case RIGHT -> tr("workspaceView.splitToRight");
      case BOTTOM -> tr("workspaceView.splitToDown");
      case LEFT -> tr("workspaceView.splitToLeft");
      case TOP -> tr("workspaceView.splitToUp");
    };
  }

  private static MenuItem item(String text, Runnable action) {
    var item = new MenuItem(text);
    // Titles come from running programs: an underscore must not become a shortcut.
    item.setMnemonicParsing(false);
    item.setOnAction(_ -> action.run());
    return item;
  }

  private void showMenu(ContextMenu menu, Node owner) {
    replaceMenu(menu);
    menu.show(owner, javafx.geometry.Side.BOTTOM, 0, 0);
  }

  private void showMenu(ContextMenu menu, Node owner, double screenX, double screenY) {
    replaceMenu(menu);
    menu.show(owner, screenX, screenY);
  }

  private void replaceMenu(ContextMenu menu) {
    if (openMenu != null) {
      openMenu.hide();
    }
    // By default, the key or the press that closes a menu also reaches what is behind it.
    menu.setConsumeAutoHidingEvents(true);
    // The rest of that click must not reach it either. The next press resets this.
    menu.setOnAutoHide(_ -> closingMenu = true);
    openMenu = menu;
  }

  /**
   * A click outside a menu only closes it. JavaFX does not close it when the click is on the node
   * that opened it. That is right for a button, but here the node can be a whole terminal.
   */
  private void installMenuClosing() {
    addEventFilter(MouseEvent.ANY, event -> {
      var type = event.getEventType();
      if (type == MouseEvent.MOUSE_PRESSED) {
        closingMenu = openMenu != null && openMenu.isShowing();
        if (closingMenu) {
          openMenu.hide();
        }
      }
      if (closingMenu && (type == MouseEvent.MOUSE_PRESSED || type == MouseEvent.DRAG_DETECTED
          || type == MouseEvent.MOUSE_DRAGGED || type == MouseEvent.MOUSE_RELEASED
          || type == MouseEvent.MOUSE_CLICKED)) {
        event.consume();
      }
    });
  }

  void moveToNewTab(PaneId pane) {
    int index = workspace.tabs().indexOf(workspace.tabOf(pane));
    apply(workspace.movePaneToNewTab(pane, new TabId(++lastId), index + 1));
  }

  void moveIntoTab(PaneId pane, TabId tab) {
    apply(workspace.movePane(pane, workspace.tab(tab).focused(), Side.RIGHT));
  }

  private void moveTab(TabId tab, int offset) {
    int index = workspace.tabs().indexOf(workspace.tab(tab));
    int gap = offset < 0 ? index - 1 : index + 2;
    if (gap >= 0 && gap <= workspace.tabs().size()) {
      apply(workspace.moveTabToGap(tab, gap));
    }
  }

  // --- Keyboard ---

  private void installShortcuts() {
    shortcuts.register(Command.NEW_TAB, this::newTab);
    shortcuts.register(Command.RUN_ON_ALL, this::runOnAllTerminals);
    shortcuts.register(Command.COPY, () -> onInput(
        TextInputControl::copy, TerminalPane::copy, TerminalPane::copyFileNames));
    shortcuts.register(Command.PASTE, () -> onInput(
        TextInputControl::paste, TerminalPane::paste, _ -> {
        }));
    shortcuts.register(Command.CLOSE_PANE, () -> onFocused(this::closePane));
    shortcuts.register(Command.SPLIT_RIGHT, () -> onFocused(pane -> split(pane, Side.RIGHT)));
    shortcuts.register(Command.SPLIT_BELOW, () -> onFocused(pane -> split(pane, Side.BOTTOM)));
    shortcuts.register(Command.FILES, () -> onFocused(this::toggleFiles));
    shortcuts.register(Command.FILE_MANAGER, () -> onFocused(this::toggleFileManager));
    shortcuts.register(Command.FORWARDS, () -> onFocused(this::toggleForwards));
    shortcuts.register(Command.MAXIMIZE, () -> onFocused(pane -> apply(workspace.toggleMaximized(pane))));
    shortcuts.register(Command.MOVE_TO_NEW_WINDOW, () -> onFocused(this::movePaneToNewWindow));
    shortcuts.register(Command.MOVE_TO_NEW_TAB, () -> onFocused(this::moveToNewTab));
    shortcuts.register(Command.RENAME_TAB, () -> workspace.selected().ifPresent(this::rename));
    shortcuts.register(Command.PREVIOUS_TAB, () -> apply(workspace.selectRelative(-1)));
    shortcuts.register(Command.NEXT_TAB, () -> apply(workspace.selectRelative(1)));
    shortcuts.register(Command.MOVE_TAB_LEFT, () -> workspace.selected().ifPresent(tab -> moveTab(tab, -1)));
    shortcuts.register(Command.MOVE_TAB_RIGHT, () -> workspace.selected().ifPresent(tab -> moveTab(tab, 1)));
    shortcuts.register(Command.FOCUS_LEFT, () -> apply(workspace.focusNeighbor(Side.LEFT)));
    shortcuts.register(Command.FOCUS_RIGHT, () -> apply(workspace.focusNeighbor(Side.RIGHT)));
    shortcuts.register(Command.FOCUS_UP, () -> apply(workspace.focusNeighbor(Side.TOP)));
    shortcuts.register(Command.FOCUS_DOWN, () -> apply(workspace.focusNeighbor(Side.BOTTOM)));
    shortcuts.register(Command.SWAP_LEFT, () -> apply(workspace.swapWithNeighbor(Side.LEFT)));
    shortcuts.register(Command.SWAP_RIGHT, () -> apply(workspace.swapWithNeighbor(Side.RIGHT)));
    shortcuts.register(Command.SWAP_UP, () -> apply(workspace.swapWithNeighbor(Side.TOP)));
    shortcuts.register(Command.SWAP_DOWN, () -> apply(workspace.swapWithNeighbor(Side.BOTTOM)));
    shortcuts.setShortcuts(Settings.defaultShortcuts());
    shortcuts.install(this, () -> !tabBar.isEditing());
  }

  /**
   * Acts on what has the keyboard: a password copied for a prompt must never end up in a terminal,
   * so it gets nothing if it does not have the keyboard.
   *
   * @param otherwise when it is something else beside the terminal
   */
  private void onInput(Consumer<TextInputControl> onField, Consumer<TerminalPane> onTerminal,
                       Consumer<TerminalPane> otherwise) {
    if (getScene().getFocusOwner() instanceof TextInputControl field) {
      onField.accept(field);
    } else {
      onFocused(pane -> {
        var terminal = frames.get(pane).terminal();
        if (Focus.isInside(terminal.view())) {
          onTerminal.accept(terminal);
        } else {
          otherwise.accept(terminal);
        }
      });
    }
  }

  private void onFocused(Consumer<PaneId> action) {
    workspace.selectedTab().map(TabState::focused).ifPresent(action);
  }

  // --- Dragging ---

  private void installDragFilters() {
    // During a drag no key may reach a terminal. Registered first, so it also blocks shortcuts.
    addEventFilter(KeyEvent.ANY, event -> {
      if (drag.isInProgress()) {
        if (event.getEventType() == KeyEvent.KEY_PRESSED && event.getCode() == KeyCode.ESCAPE) {
          drag.cancel();
        }
        event.consume();
      }
    });
    // Leaving the window, not one of its nodes.
    EventHandler<MouseEvent> leaving = event -> {
      if (event.getTarget() instanceof Scene) {
        drag.pointerLeftWindow();
      }
    };
    sceneProperty().subscribe((before, now) -> {
      if (before != null) {
        before.removeEventFilter(MouseEvent.MOUSE_EXITED, leaving);
      }
      if (now != null) {
        now.addEventFilter(MouseEvent.MOUSE_EXITED, leaving);
      }
    });
    // A pointer moving with no button pressed means that the release event was lost.
    addEventFilter(MouseEvent.MOUSE_MOVED, _ -> {
      if (drag.isInProgress()) {
        drag.reset();
      }
    });
  }

  private final class DragHost implements DragGesture.Host {

    @Override
    public Optional<TabId> shownTab() {
      return WorkspaceView.this.shownTab();
    }

    @Override
    public TabId tabOf(PaneId pane) {
      return workspace.tabOf(pane).id();
    }

    @Override
    public void preview(TabId tab) {
      previewed = workspace.selected().equals(Optional.ofNullable(tab)) ? null : tab;
      render();
    }

    @Override
    public boolean isOnWindow(double screenX, double screenY) {
      return WorkspaceView.this.isOnWindow(screenX, screenY);
    }

    @Override
    public void hintOutside(DragGesture.Source source, double screenX, double screenY) {
      if (windows == null) {
        return;
      }
      var target = source == null ? Optional.<WorkspaceView>empty() : windowAt(screenX, screenY);
      showGhost(source, target.isEmpty(), screenX, screenY);
      for (var other : windows.others(WorkspaceView.this)) {
        var view = other.workspace();
        if (target.isPresent() && target.get() == view) {
          view.showIncoming(source, screenX, screenY);
        } else {
          view.hideIncoming();
        }
      }
    }

    @Override
    public void dropOutside(DragGesture.Source source, double screenX, double screenY) {
      WorkspaceView.this.dropOutside(source, screenX, screenY);
    }

    @Override
    public void drop(DragGesture.Source source, DragGesture.Target target) {
      switch (source) {
        case DragGesture.PaneSource(var pane) -> {
          switch (target) {
            case DragGesture.Beside(var other, var side) -> apply(workspace.movePane(pane, other, side));
            case DragGesture.Swap(var other) -> apply(workspace.swapPanes(pane, other));
            case DragGesture.IntoTab(var tab) -> moveIntoTab(pane, tab);
            case DragGesture.Gap(var index) -> apply(workspace.movePaneToNewTab(pane, new TabId(++lastId), index));
          }
        }
        case DragGesture.TabSource(var tab) -> {
          switch (target) {
            case DragGesture.Beside(var other, var side) -> apply(workspace.mergeTab(tab, other, side));
            case DragGesture.Gap(var index) -> apply(workspace.moveTabToGap(tab, index));
            case DragGesture.Swap _, DragGesture.IntoTab _ -> {
            }
          }
        }
      }
    }
  }
}
