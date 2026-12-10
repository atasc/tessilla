package app.tessilla.ui;

import app.tessilla.files.FileSource;
import app.tessilla.files.OperationLog;
import app.tessilla.ssh.PortForwards;
import app.tessilla.terminal.Appearance;
import app.tessilla.terminal.FinalMessage;
import app.tessilla.terminal.ProgramOutput;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.terminal.UserCancellation;
import app.tessilla.terminal.UserPrompts.Prompt;
import io.github.vlaaad.ghosttyfx.Terminal;
import io.github.vlaaad.ghosttyfx.TerminalLinkMatcher;
import io.github.vlaaad.ghosttyfx.TerminalState;
import io.github.vlaaad.ghosttyfx.TerminalView;
import javafx.application.ColorScheme;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.event.EventTarget;
import javafx.geometry.Point2D;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.text.TextAlignment;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static app.tessilla.i18n.Texts.tr;

/**
 * One terminal and its session. It can be moved to another parent without affecting the session,
 * which ends only with its program or with {@link #close()}. Use on the JavaFX thread only.
 */
public final class TerminalPane extends BorderPane implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(TerminalPane.class);

    private final TerminalSession.Factory factory;
    private final ReadOnlyStringWrapper title = new ReadOnlyStringWrapper("");

    private static final double SIDE_WIDTH = 0.45;
    private static final double FORWARDS_WIDTH = 560;
    private static final double FORWARDS_HEIGHT = 520;
    /** Seconds after which the pane shows how long it has been waiting. */
    private static final int SHOW_WAIT_AFTER = 3;

    /** Stays when the files are closed, or the session is opened again. */
    private final OperationLog fileLog = new OperationLog();
    private final StackPane content = new StackPane();
    private final Label openingText = new Label();
    private final Button cancelOpening = new Button(tr("common.cancel"));
    private final VBox opening = new VBox(10, openingText, cancelOpening);
    private final Timeline openingClock = new Timeline(new KeyFrame(Duration.seconds(1), _ -> updateOpening()));
    private long openingSince;

    private ColorScheme colorScheme = Platform.getPreferences().getColorScheme();
    /** At most one of these two panes is open. */
    private FilesPane files;
    private Stage forwardsWindow;
    private final ReadOnlyBooleanWrapper hasFiles = new ReadOnlyBooleanWrapper();
    private final ReadOnlyBooleanWrapper hasForwards = new ReadOnlyBooleanWrapper();
    /** Not null if the files must open with the session. */
    private FileTools filesWhenReady;
    private Runnable onCloseRequest;
    private Consumer<ContextMenuEvent> onMenuRequest = _ -> { };
    /** Receives the web addresses to open. */
    private Consumer<String> browser = TerminalPane::browse;
    /** Where the mouse is in the terminal, or null if it is elsewhere. */
    private Point2D pointer;
    private Appearance appearance;
    private Run run;
    private PromptForm prompt;
    /** Whether the current session has ended, or could not be opened. */
    private boolean ended;
    private boolean closed;

    public TerminalPane(TerminalSession.Factory factory, Appearance appearance, Runnable onCloseRequest) {
        this.factory = factory;
        this.appearance = appearance;
        this.onCloseRequest = onCloseRequest;
        getStyleClass().add("terminal-pane");
        content.setMinSize(0, 0);
        opening.getStyleClass().add("session-opening");
        opening.setAlignment(Pos.CENTER);
        opening.setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
        openingText.setWrapText(true);
        openingText.setTextAlignment(TextAlignment.CENTER);
        cancelOpening.setId("session-cancel");
        cancelOpening.setOnAction(_ -> cancelOpening());
        openingClock.setCycleCount(Animation.INDEFINITE);
        setCenter(content);
        getStylesheets().add(TerminalPane.class.getResource("terminal-pane.css").toExternalForm());
        start();
        // Without a scene, as while the pane moves, the last theme stays.
        sceneProperty().flatMap(scene -> scene.getPreferences().colorSchemeProperty()).subscribe(scheme -> {
            if (scheme != null) {
                colorScheme = scheme;
                run.view.setTheme(appearance.theme(scheme));
            }
        });
    }

    public TerminalView view() {
        return run.view;
    }

    /** Changes font and colors, also in the current session. */
    public void setAppearance(Appearance newAppearance) {
        appearance = newAppearance;
        applyAppearance();
    }

    private void applyAppearance() {
        run.view.setFont(appearance.font());
        run.view.setTheme(appearance.theme(colorScheme));
    }

    /** Changes what the button that closes the pane does, for example in another window. */
    void setOnCloseRequest(Runnable action) {
        onCloseRequest = action;
    }

    /** Changes how web addresses are opened. For the tests. */
    void setBrowser(Consumer<String> action) {
        browser = action;
    }

    /**
     * The address of the link under the mouse, if there is one. GhosttyFX does not look for it when the
     * program uses the mouse, so it is looked for here too.
     */
    Optional<String> hoveredLink() {
        var view = run.view;
        var link = Optional.ofNullable(view.getHoveredLink());
        if (link.isEmpty() && pointer != null) {
            link = TerminalLinks.at(view, pointer.getX(), pointer.getY());
        }
        return link.map(TerminalLinks::address);
    }

    /**
     * Opens a web address in the browser. Other kinds of link are ignored: a program could use them to
     * open local files, or start other programs.
     */
    void openLink(String address) {
        if (isWebAddress(address)) {
            browser.accept(address);
        }
    }

    static boolean isWebAddress(String address) {
        try {
            var scheme = URI.create(address).getScheme();
            return scheme != null && List.of("http", "https").contains(scheme.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    private static void browse(String address) {
        Thread.ofPlatform().daemon().name("tessilla-open-link").start(() -> {
            try {
                // macOS has "open" instead of "xdg-open".
                var opener = System.getProperty("os.name", "").startsWith("Mac") ? "open" : "xdg-open";
                var process = new ProcessBuilder(opener, address).redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                if (process.waitFor() != 0) {
                    LOG.warn("{} could not open a link, exit code {}", opener, process.exitValue());
                }
            } catch (IOException e) {
                LOG.warn("Could not open a link", e);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /** Puts a text in the clipboard of the desktop. */
    static void copyText(String text) {
        var content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }

    /** Changes what opens the menu of the terminal, for example in another window. */
    void setOnMenuRequest(Consumer<ContextMenuEvent> action) {
        onMenuRequest = action;
    }

    private boolean acceptsInput() {
        return !ended && run.view.getTerminalState() instanceof TerminalState.Running;
    }

    boolean canCopy() {
        return run.view.canCopySelection();
    }

    void copy() {
        run.view.copySelection();
    }

    boolean canPaste() {
        return acceptsInput() && run.view.canPasteClipboard();
    }

    void paste() {
        if (canPaste()) {
            run.view.pasteClipboard();
        }
    }

    /**
     * Types a command and runs it, where the session is open. Unlike what the user types, it leaves
     * the keyboard where it is: the same command goes to every terminal, and only one has the focus.
     *
     * @return whether the terminal took it
     */
    boolean sendCommand(String command) {
        return acceptsCommand() && run.view.sendText(command + "\r");
    }

    /** Whether a command typed now would reach the program. */
    boolean acceptsCommand() {
        return acceptsInput();
    }

    /** Whether the session has ended: only reconnecting or restarting brings the terminal back. */
    boolean sessionEnded() {
        return ended;
    }

    /**
     * Types a text and, if asked, runs it. Like {@link #sendCommand}, it leaves the keyboard alone.
     *
     * @return whether the terminal took it
     */
    boolean type(String text, boolean enter) {
        return acceptsCommand() && run.view.sendText(enter ? text + "\r" : text);
    }

    /**
     * Everything the terminal shows, scrollback included. GhosttyFX has no public method for this,
     * so this one selects all the text, reads the selection with an internal method and clears it:
     * the selection of the user, if any, is lost. If a future version changes that method, the text
     * cannot be read any more and this returns an empty string.
     */
    String contents() {
        try {
            if (!run.view.selectAll()) {
                return "";
            }
            var selected = TerminalView.class.getDeclaredMethod("selectedText");
            selected.setAccessible(true);
            var text = (String) selected.invoke(run.view);
            var clear = TerminalView.class.getDeclaredMethod("clearSelection");
            clear.setAccessible(true);
            clear.invoke(run.view);
            return text == null ? "" : text;
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.warn("Could not read the text of the terminal: {}", e.toString());
            return "";
        }
    }

    /** Types a text, which must have no control characters, and shows the terminal. */
    private boolean insert(String text) {
        if (!acceptsInput() || !run.view.sendText(text)) {
            return false;
        }
        setFilesWide(false);
        run.view.requestFocus();
        return true;
    }

    /** Copies the names of the selected remote files, if their list has the keyboard. */
    void copyFileNames() {
        if (files != null) {
            files.copyNames();
        }
    }

    /**
     * A right click always opens the menu, also in programs that use the mouse, which never receive it:
     * programs such as Claude Code have no use for it, and Shift is taken by the selection.
     */
    private void installMenu(TerminalView view) {
        var forMenu = new boolean[1];
        view.addEventFilter(MouseEvent.ANY, event -> {
            if (event.getButton() != MouseButton.SECONDARY) {
                return;
            }
            if (event.getEventType() == MouseEvent.MOUSE_PRESSED) {
                forMenu[0] = view.isMouseTrackingEnabled();
                if (forMenu[0]) {
                    view.requestFocus();
                }
            }
            if (forMenu[0]) {
                event.consume();
            }
        });
        view.addEventHandler(ContextMenuEvent.CONTEXT_MENU_REQUESTED, event -> {
            // The search field has its own menu.
            if (isInTextField(event.getTarget())) {
                return;
            }
            onMenuRequest.accept(event);
            event.consume();
        });
    }

    /**
     * Links open with a click, or with Shift and a click if the program uses the mouse. While Shift is
     * held, the mouse selects text, as in other terminals, and the program does not see it. The program
     * gets the mouse back when Shift is released, but not during a click: the end of that click would
     * reach it alone.
     */
    private void installLinksAndSelection(Run current) {
        var view = current.view;
        view.setOsc8LinkAction(this::openLink);
        view.getLinkMatchers().setAll(view.defaultLinkMatchers().stream()
                .map(matcher -> new TerminalLinkMatcher(matcher.pattern(), match -> openLink(match.group())))
                .toList());
        installLinksForMousePrograms(view);
        var mouse = new MouseHandover(current);
        view.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.SHIFT) {
                mouse.shiftHeld = true;
                if (view.isMouseTrackingEnabled()) {
                    mouse.suspend();
                }
            }
        });
        view.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
            if (event.getCode() == KeyCode.SHIFT) {
                mouse.shiftHeld = false;
                mouse.resumeIfDone();
            }
        });
        view.addEventFilter(MouseEvent.MOUSE_PRESSED, _ -> mouse.buttonHeld = true);
        // After the terminal has handled the release, which can open a link.
        view.addEventFilter(MouseEvent.MOUSE_RELEASED, _ -> Platform.runLater(() -> {
            mouse.buttonHeld = false;
            mouse.resumeIfDone();
        }));
        view.focusedProperty().subscribe(focused -> {
            if (!focused) {
                mouse.shiftHeld = false;
                mouse.buttonHeld = false;
                mouse.resumeIfDone();
            }
        });
    }

    /**
     * When the program uses the mouse, GhosttyFX gives it every click and shows no links. A click on a
     * link opens it instead, and the program receives no part of it, not even a drag that starts there.
     * Text is still selected with Shift. The pointer becomes a hand above a link.
     */
    private void installLinksForMousePrograms(TerminalView view) {
        var pressed = new String[1];
        view.addEventFilter(MouseEvent.ANY, event -> {
            var type = event.getEventType();
            if (type == MouseEvent.MOUSE_EXITED || type == MouseEvent.MOUSE_EXITED_TARGET) {
                pointer = null;
                return;
            }
            pointer = new Point2D(event.getX(), event.getY());
            if (type == MouseEvent.MOUSE_PRESSED) {
                pressed[0] = null;
                if (event.getButton() == MouseButton.PRIMARY && !event.isShiftDown() && !event.isShortcutDown()
                        && view.isMouseTrackingEnabled()) {
                    pressed[0] = TerminalLinks.at(view, event.getX(), event.getY())
                            .map(TerminalLinks::address).orElse(null);
                }
            }
            if (pressed[0] == null) {
                return;
            }
            event.consume();
            if (type == MouseEvent.MOUSE_RELEASED) {
                var address = pressed[0];
                pressed[0] = null;
                // A drag that ends on another link, or elsewhere, opens nothing.
                if (TerminalLinks.at(view, event.getX(), event.getY()).map(TerminalLinks::address)
                        .filter(address::equals).isPresent()) {
                    openLink(address);
                }
            }
        });
        // After GhosttyFX, which sets the pointer of the program at each movement.
        view.addEventHandler(MouseEvent.MOUSE_MOVED, event -> {
            if (view.isMouseTrackingEnabled()) {
                var onLink = TerminalLinks.at(view, event.getX(), event.getY()).isPresent();
                Platform.runLater(() -> {
                    if (onLink && view.isMouseTrackingEnabled()) {
                        view.setCursor(Cursor.HAND);
                    }
                });
            }
        });
    }

    /** Whether the screen has the mouse instead of the program, and what keeps it there. */
    private static final class MouseHandover {

        private final Run run;
        private boolean suspended;
        private boolean shiftHeld;
        private boolean buttonHeld;

        private MouseHandover(Run run) {
            this.run = run;
        }

        private void suspend() {
            if (!suspended) {
                suspended = run.suspendMouse();
            }
        }

        private void resumeIfDone() {
            if (suspended && !shiftHeld && !buttonHeld) {
                suspended = false;
                run.resumeMouse();
            }
        }
    }

    /**
     * After the end of a connection, Space opens it again. As with a button, this happens when the key
     * is released: otherwise the space could reach the new session, or the field of a password.
     */
    private void installReconnect(TerminalView view) {
        var pressed = new boolean[1];
        view.addEventFilter(KeyEvent.ANY, event -> {
            if (!ended || !factory.reconnects() || isInTextField(event.getTarget()) || event.isShiftDown()
                    || event.isControlDown() || event.isAltDown() || event.isMetaDown()) {
                return;
            }
            if (event.getEventType() == KeyEvent.KEY_TYPED) {
                if (event.getCharacter().equals(" ")) {
                    event.consume();
                }
            } else if (event.getCode() == KeyCode.SPACE) {
                event.consume();
                if (event.getEventType() == KeyEvent.KEY_PRESSED) {
                    pressed[0] = true;
                } else if (pressed[0]) {
                    // The space being typed when the connection ended was pressed before.
                    pressed[0] = false;
                    restart();
                }
            }
        });
    }

    private static boolean isInTextField(EventTarget target) {
        for (var node = target instanceof Node start ? start : null; node != null; node = node.getParent()) {
            if (node instanceof TextInputControl) {
                return true;
            }
        }
        return false;
    }

    /** Title set by the running program, or an empty string. */
    public ReadOnlyStringProperty titleProperty() {
        return title.getReadOnlyProperty();
    }

    /** Whether closing the pane now would interrupt a program or a transfer. */
    public boolean busy() {
        return run.busy() || files != null && files.isBusy();
    }

    /** Whether the session can show the files of its host. */
    public boolean hasFiles() {
        return run.files().isPresent();
    }

    /**
     * Whether the files can be shown, as a property, for the buttons of the header: they are beside
     * the terminal the whole time, while a menu is built again each time it opens.
     */
    public ReadOnlyBooleanProperty hasFilesProperty() {
        return hasFiles.getReadOnlyProperty();
    }

    /** Whether the ports can be forwarded, as a property. See {@link #hasFilesProperty}. */
    public ReadOnlyBooleanProperty hasForwardsProperty() {
        return hasForwards.getReadOnlyProperty();
    }

    /** The session opened, ended or was replaced: what it can do changed with it. */
    private void refreshTools() {
        hasFiles.set(hasFiles());
        hasForwards.set(hasForwards());
    }

    /** Shows or hides the files of the remote host. Asks before it interrupts a transfer. */
    public void toggleFiles(FileTools tools) {
        if (files == null) {
            run.files().ifPresent(source -> {
                files = new FilesPane(source, tools, fileLog, factory.key(), run.view.currentDirectoryProperty(),
                        this::insert, this::setFilesWide, () -> toggleFiles(tools));
                files.prefWidthProperty().bind(widthProperty().multiply(SIDE_WIDTH));
                setRight(files);
            });
        } else if (files.confirmClose()) {
            hideFiles();
            requestFocus();
        }
    }

    /**
     * Shows the local and the remote files in place of the terminal, which keeps running, or hides
     * them. Asks before it interrupts a transfer.
     */
    void toggleFileManager(FileTools tools) {
        if (files == null) {
            toggleFiles(tools);
            setFilesWide(true);
        } else if (files.isWide()) {
            toggleFiles(tools);
        } else {
            setFilesWide(true);
        }
    }

    /** Shows the local and the remote files as soon as the session is open. */
    void showFileManagerWhenReady(FileTools tools) {
        if (hasFiles()) {
            if (files == null || !files.isWide()) {
                toggleFileManager(tools);
            }
        } else {
            filesWhenReady = tools;
        }
    }

    private void openRequestedFiles(Run source) {
        if (!closed && source == run && filesWhenReady != null) {
            var tools = filesWhenReady;
            filesWhenReady = null;
            showFileManagerWhenReady(tools);
        }
    }

    private void setFilesWide(boolean wide) {
        if (files == null || files.isWide() == wide) {
            return;
        }
        boolean hadFocus = Focus.isInside(this);
        // Out of the scene, the terminal keeps its size, so its program does not draw everything again.
        setRight(null);
        setCenter(wide ? files : content);
        files.setWide(wide);
        if (!wide) {
            setRight(files);
        }
        if (hadFocus) {
            requestFocus();
        }
    }

    /** Whether the session can forward ports. */
    public boolean hasForwards() {
        return run.forwards().isPresent();
    }

    /**
     * Shows or hides the forwarded ports, which stay open in both cases. They are in a window of
     * their own, not beside the terminal: a port is opened once and then used, so the terminal
     * stays whole and in sight, and the files can be open at the same time.
     */
    public void toggleForwards(FileTools tools) {
        if (forwardsWindow != null) {
            hideForwards();
            requestFocus();
            return;
        }
        var available = run.forwards();
        if (available.isEmpty() || getScene() == null) {
            return;
        }
        var pane = new ForwardsPane(available.get(), tools.dialogs(), () -> toggleForwards(tools));
        forwardsWindow = window(pane, titleProperty().get());
        forwardsWindow.show();
    }

    /** A window of its own, which follows the theme of the one that opened it and closes with it. */
    private Stage window(Parent content, String host) {
        var stage = new Stage();
        stage.initOwner(getScene().getWindow());
        stage.setTitle(host.isEmpty() ? tr("forwardsPane.title")
                : tr("forwardsPane.windowTitle", host));
        var scene = new Scene(content, FORWARDS_WIDTH, FORWARDS_HEIGHT);
        // The sheets of the window that opened it, which Themes keeps up to date for both.
        Bindings.bindContent(scene.getStylesheets(), getScene().getStylesheets());
        scene.getPreferences().colorSchemeProperty()
                .bind(getScene().getPreferences().colorSchemeProperty());
        stage.setScene(scene);
        // Closing it from its own frame leaves nothing behind.
        stage.setOnHidden(_ -> forwardsWindow = null);
        return stage;
    }

    private void hideForwards() {
        if (forwardsWindow != null) {
            var closing = forwardsWindow;
            forwardsWindow = null;
            Bindings.unbindContent(closing.getScene().getStylesheets(), getScene().getStylesheets());
            closing.close();
        }
    }

    /** Tells which ports could not be opened, without covering the terminal. */
    private void showForwardProblems(Run source) {
        if (closed || source != run) {
            return;
        }
        var problems = source.forwards().stream().flatMap(ports -> ports.list().stream())
                .filter(status -> !status.active())
                .map(status -> status.forward().label() + ": " + status.problem())
                .toList();
        if (problems.isEmpty()) {
            return;
        }
        var text = new Label(tr("terminalPane.portsNotOpened", String.join(". ", problems)));
        text.setWrapText(true);
        text.setMinHeight(USE_PREF_SIZE);
        text.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(text, Priority.ALWAYS);
        var bar = new HBox(text);
        var hide = Icons.button(FontAwesomeSolid.TIMES, "ports-hide", tr("terminalPane.hide"), () -> {
            if (getBottom() == bar) {
                setBottom(null);
            }
        });
        hide.setFocusTraversable(false);
        bar.getChildren().add(hide);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().addAll("session-ended", "session-warning", "problem");
        if (getBottom() == null) {
            setBottom(bar);
        }
    }

    private void hideFiles() {
        hideFiles(false);
    }

    private void hideFiles(boolean resumable) {
        if (files != null) {
            files.close(resumable);
            files = null;
            setRight(null);
            setCenter(content);
        }
    }

    /** Whether this is a connection to a host, which {@link #reconnect} can open again. */
    boolean canReconnect() {
        return factory.reconnects();
    }

    /** Whether the connection is open, or is being opened. */
    boolean canDisconnect() {
        return factory.reconnects() && !closed && !ended;
    }

    /**
     * Ends the connection, or gives up opening it. The pane and its text stay. Asks before it
     * interrupts a transfer.
     */
    void disconnect() {
        // While the user answers, the connection can end by itself.
        if (!canDisconnect() || files != null && !files.confirmDisconnect() || !canDisconnect()) {
            return;
        }
        hideFiles(true);
        hideForwards();
        requestFocus();
        if (run.cancelOpening()) {
            hideOpening();
            showEnded(withHint(tr("terminalPane.canceled")), false);
        } else {
            // Shown at once, because a server that does not answer can delay the real end.
            run.disconnect();
            showEnded(tr("terminalPane.disconnected"), false);
        }
    }

    /** Like {@link #restart}, but it also asks before it interrupts a transfer. */
    void reconnect() {
        if (!canDisconnect()) {
            restart();
        } else if (files == null || files.confirmDisconnect()) {
            replaceSession();
        }
    }

    /** Replaces the current session with a new one from the same factory. */
    public void restart() {
        if (files == null || files.confirmLosingText()) {
            replaceSession();
        }
    }

    private void replaceSession() {
        if (closed) {
            return;
        }
        // The connection may have been lost: the same transfers can continue with the next one.
        hideFiles(true);
        hideForwards();
        run.close();
        hideOpening();
        setBottom(null);
        start();
        requestFocus();
    }

    @Override
    public void requestFocus() {
        if (files != null && files.isWide()) {
            files.focusFiles();
        } else if (prompt != null) {
            prompt.focusFirst();
        } else {
            run.view.requestFocus();
        }
    }

    @Override
    public void close() {
        closed = true;
        openingClock.stop();
        hideFiles();
        hideForwards();
        run.close();
    }

    private void start() {
        var current = new Run();
        run = current;
        ended = false;
        applyAppearance();
        current.view.terminalStateProperty().subscribe(state -> onState(current, state));
        // Until the program sets a title, GhosttyFX shows a generic one.
        var generic = current.view.getTitle();
        current.view.titleProperty().subscribe(text -> {
            if (current == run) {
                // A connection keeps the name it has in the list: only a shell without one
                // takes the title from the program.
                var program = text == null || text.isBlank() || text.equals(generic) ? "" : text.strip();
                title.set(factory.title().isEmpty() ? program : factory.title());
            }
        });
        installMenu(current.view);
        installLinksAndSelection(current);
        installReconnect(current.view);
        content.getChildren().setAll(current.view);
    }

    private void onState(Run source, TerminalState state) {
        if (closed || source != run) {
            return;
        }
        if (source.isDisconnected()) {
            // Already shown. Closing the session can also look like an error.
            return;
        }
        switch (state) {
            case TerminalState.Failed(var error) when error instanceof UserCancellation ->
                    showEnded(withHint(describe(error)), false);
            case TerminalState.Failed(var error) -> {
                LOG.warn("Terminal session failed", error);
                showEnded(withHint(tr("terminalPane.failed", describe(error))), true);
            }
            case TerminalState.Closed() -> {
                var code = source.exitCode();
                showEnded(code < 0 ? tr("terminalPane.ended") : tr("terminalPane.endedWithCode", code),
                        code > 0);
            }
            case null, default -> {
                if (getBottom() != null && !getBottom().getStyleClass().contains("session-warning")) {
                    setBottom(null);
                }
            }
        }
        if (state instanceof TerminalState.Failed || state instanceof TerminalState.Closed) {
            hideOpening();
        }
        refreshTools();
    }

    /** Adds how to connect. After a session that was open, {@link #withFinalMessage} explains it. */
    private String withHint(String text) {
        return factory.reconnects() ? tr("terminalPane.withHint", text.replaceFirst("\\.$", "")) : text;
    }

    private Terminal withFinalMessage(TerminalSession session) throws Exception {
        if (!factory.reconnects()) {
            return session;
        }
        // The name of a host must not send commands to the terminal.
        var name = factory.title().replaceAll("\\p{Cc}", "");
        return new FinalMessage(session, "\033[7m SSH \033[0m " + tr("terminalPane.sessionClosed", name),
                tr("terminalPane.reconnectHint"));
    }

    private void showEnded(String text, boolean problem) {
        ended = true;
        // Includes the button that cancels, which is no longer in the pane.
        boolean hadFocus = Focus.isInside(this) || getScene() != null && getScene().getFocusOwner() == cancelOpening;
        var message = new Label(text);
        message.setWrapText(true);
        message.setMinHeight(USE_PREF_SIZE);
        message.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(message, Priority.ALWAYS);
        var restart = Icons.button(FontAwesomeSolid.REDO, "session-restart", factory.restartLabel(),
                this::restart);
        var close = Icons.button(FontAwesomeSolid.TIMES, "session-close", tr("common.close"),
                () -> onCloseRequest.run());

        var bar = new HBox(message, restart, close);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("session-ended");
        if (problem) {
            bar.getStyleClass().add("problem");
        }
        setBottom(bar);
        // A session ending in the background must not steal the keyboard from another pane.
        if (hadFocus) {
            if (factory.reconnects() && (files == null || !files.isWide())) {
                // Only Space connects again, and the text can still be scrolled and copied.
                run.view.requestFocus();
            } else {
                restart.requestFocus();
            }
        }
    }

    private void showOpening(Run source, boolean visible) {
        if (source != run) {
            return;
        }
        refreshTools();
        hideOpening();
        if (visible && !closed && !source.isCancelled() && !factory.title().isEmpty()) {
            openingSince = System.nanoTime();
            updateOpening();
            content.getChildren().add(1, opening);
            openingClock.play();
        }
    }

    private void hideOpening() {
        openingClock.stop();
        content.getChildren().remove(opening);
    }

    private void updateOpening() {
        if (prompt != null) {
            // Now the user is the one being waited for.
            openingSince = System.nanoTime();
        }
        long seconds = (System.nanoTime() - openingSince) / 1_000_000_000;
        openingText.setText(seconds < SHOW_WAIT_AFTER ? tr("terminalPane.connecting", factory.title())
                : tr("terminalPane.connectingFor", factory.title(), seconds));
    }

    /** Takes effect at once, even if what is being waited for cannot be interrupted. */
    private void cancelOpening() {
        if (run.cancelOpening()) {
            hideOpening();
            showEnded(withHint(tr("terminalPane.canceled")), false);
        }
    }

    private void showPrompt(Run source, Prompt request, CompletableFuture<Optional<List<String>>> result) {
        if (closed || source != run) {
            result.cancel(false);
        }
        if (result.isDone()) {
            return;
        }
        // Only the pane in use may take the keyboard: a password being typed elsewhere must not end up here.
        boolean hadFocus = Focus.isInside(this);
        var form = new PromptForm(request, result);
        prompt = form;
        content.getChildren().add(form);
        if (hadFocus) {
            form.focusFirst();
        }
        result.whenComplete((_, _) -> runOnFxThread(() -> {
            boolean formHadFocus = Focus.isInside(form);
            form.clear();
            content.getChildren().remove(form);
            if (prompt == form) {
                prompt = null;
                if (formHadFocus) {
                    run.view.requestFocus();
                }
            }
        }));
    }

    private static void runOnFxThread(Runnable action) {
        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }

    private static final class OpeningCancelled extends IOException implements UserCancellation {

        private OpeningCancelled() {
            super(tr("terminalPane.canceled"));
        }
    }

    private static String describe(Exception error) {
        var message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    /** A view bound to a single session. Also covers closing while the session is still opening. */
    private final class Run implements AutoCloseable {

        private final Set<CompletableFuture<?>> prompts = new HashSet<>();
        private TerminalSession session;
        private boolean cancelled;
        private boolean disconnected;
        /** The thread that is opening the session, or null. */
        private Thread opener;
        /** The output of the session, once it is open. */
        private volatile ProgramOutput output;
        /** Must stay last: creating it calls {@link #open} on another thread, which uses the other fields. */
        private final TerminalView view = new TerminalView(this::open);

        private Terminal open(int columns, int rows) throws Exception {
            synchronized (this) {
                if (cancelled) {
                    throw new OpeningCancelled();
                }
                opener = Thread.currentThread();
            }
            Platform.runLater(() -> showOpening(this, true));
            TerminalSession opened = null;
            try {
                opened = factory.open(columns, rows, this::ask);
            } catch (Exception e) {
                throw isCancelled() ? new OpeningCancelled() : e;
            } finally {
                synchronized (this) {
                    opener = null;
                    session = opened;
                    if (cancelled) {
                        // From here on, an interruption would disturb something else.
                        Thread.interrupted();
                        if (opened != null) {
                            opened.close();
                        }
                    }
                }
                Platform.runLater(() -> showOpening(this, false));
            }
            if (isCancelled()) {
                throw new OpeningCancelled();
            }
            Platform.runLater(() -> {
                showForwardProblems(this);
                openRequestedFiles(this);
            });
            var watched = new ProgramOutput(withFinalMessage(opened),
                    text -> Platform.runLater(() -> copyText(text)));
            output = watched;
            return watched;
        }

        /** Returns false if the session is not open. */
        private boolean suspendMouse() {
            var current = output;
            if (current == null) {
                return false;
            }
            current.suspendMouse();
            return true;
        }

        private void resumeMouse() {
            var current = output;
            if (current != null) {
                current.resumeMouse();
            }
        }

        private synchronized boolean isCancelled() {
            return cancelled;
        }

        /** Gives up without waiting. Returns false if it is too late, or already done. */
        private boolean cancelOpening() {
            List<CompletableFuture<?>> pending;
            synchronized (this) {
                if (opener == null || cancelled) {
                    return false;
                }
                cancelled = true;
                opener.interrupt();
                pending = List.copyOf(prompts);
            }
            pending.forEach(result -> result.cancel(false));
            return true;
        }

        private synchronized boolean isDisconnected() {
            return disconnected;
        }

        /** Ends the session but not the view, which keeps its text. */
        private synchronized void disconnect() {
            disconnected = true;
            if (session != null) {
                session.close();
            } else {
                // It has not started to open yet, so it never will.
                cancelled = true;
            }
        }

        private CompletableFuture<Optional<List<String>>> ask(Prompt request) {
            var result = new CompletableFuture<Optional<List<String>>>();
            synchronized (this) {
                if (cancelled) {
                    result.cancel(false);
                    return result;
                }
                prompts.add(result);
            }
            result.whenComplete((_, _) -> {
                synchronized (this) {
                    prompts.remove(result);
                }
            });
            Platform.runLater(() -> showPrompt(this, request, result));
            return result;
        }

        private synchronized boolean busy() {
            return session != null && session.busy();
        }

        private synchronized Optional<FileSource> files() {
            return session == null || cancelled || disconnected ? Optional.empty() : session.files();
        }

        private synchronized Optional<PortForwards> forwards() {
            return session == null || cancelled || disconnected ? Optional.empty() : session.forwards();
        }

        private synchronized int exitCode() {
            return session == null ? -1 : session.exitCode().orElse(-1);
        }

        @Override
        public void close() {
            List<CompletableFuture<?>> pending;
            synchronized (this) {
                cancelled = true;
                pending = List.copyOf(prompts);
                if (session != null) {
                    session.close();
                }
            }
            pending.forEach(result -> result.cancel(false));
            view.close();
        }
    }
}
