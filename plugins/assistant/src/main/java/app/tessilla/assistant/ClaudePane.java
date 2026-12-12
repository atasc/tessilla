package app.tessilla.assistant;

import app.tessilla.assistant.ClaudeChat.Decision;
import app.tessilla.assistant.ClaudeChat.Event;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.*;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static app.tessilla.assistant.Strings.tr;

/**
 * A conversation with Claude beside the terminals. Claude Code does the work; this panel shows its
 * answers, the tools it uses and asks the user before it uses them, when its settings say so.
 */
public final class ClaudePane extends BorderPane implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(ClaudePane.class);
  private static final int MAX_RESULT_CHARS = 20_000;

  private final ClaudeChat chat;
  private final Supplier<Optional<String>> activeTab;
  private final VBox messages = new VBox();
  private final ScrollPane scroll = new ScrollPane(messages);
  private final Label model = new Label();
  private final TextArea input = new TextArea();
  private final CheckBox context = new CheckBox();
  private final HBox status;
  private final Map<String, ToolRow> tools = new HashMap<>();
  private final Node welcome;
  /**
   * Says why Claude cannot use Tessilla, while the server is not running.
   */
  private final Label serverNotice = new Label();
  private final Supplier<String> serverProblem;
  /**
   * The answer while Claude writes it, shown as plain text until it is complete.
   */
  private Label writing;
  private final StringBuilder written = new StringBuilder();
  private boolean busy;
  private final History history;
  private final Runnable signIn;
  private final Function<String, Optional<String>> hostNames;
  /**
   * The last message sent to Claude, as Claude received it.
   */
  private String sent;
  /**
   * The card that asks to sign in, while Claude waits for it, or null.
   */
  private VBox signInCard;
  /**
   * The error that Claude reported in this turn, already shown, or null.
   */
  private String failure;
  /**
   * The sent messages while the user goes through them, or null.
   */
  private List<String> browsed;
  private int browsedIndex;
  /**
   * What the user was writing before going through the sent messages.
   */
  private String draft = "";
  /**
   * The messages written while Claude works, sent together when its turn ends.
   */
  private final List<String> queued = new ArrayList<>();
  private final VBox queue = new VBox(4);
  /**
   * The user stopped Claude in this turn: the queued messages go back to the input.
   */
  private boolean interrupted;

  private final Button windowButton = Icons.button(FontAwesomeSolid.EXTERNAL_LINK_ALT, "claude-window",
      tr("claudePane.window"), () -> {
      });

  /**
   * @param chats         starts a conversation that reports to the given listener
   * @param history       the messages sent before, also from other windows
   * @param activeTab     the title of the terminal the user is looking at, if any
   * @param openInTab     opens Claude Code in a terminal instead
   * @param signIn        opens a terminal where the user signs in to Claude
   * @param hostNames     the name of the saved host with an id, which Claude uses and the user does not know
   * @param showActivity  shows what the assistants have done, in its own window
   * @param serverProblem why the server of Tessilla is not running although it is enabled, or empty
   */
  public ClaudePane(Function<Consumer<Event>, ClaudeChat> chats, History history,
                    Supplier<Optional<String>> activeTab, Runnable openInTab, Runnable signIn,
                    Function<String, Optional<String>> hostNames, Runnable showActivity, Runnable onClose,
                    Supplier<String> serverProblem) {
    this.hostNames = hostNames;
    this.serverProblem = serverProblem;
    this.chat = chats.apply(event -> Platform.runLater(() -> handle(event)));
    this.history = history;
    this.signIn = signIn;
    this.activeTab = activeTab;
    setId("claude-pane");
    // Beside the terminals, with the colors of their frame, which come from the terminal scheme.
    getStyleClass().addAll("claude-pane", "tessilla-frame");
    getStylesheets().add(ClaudePane.class.getResource("claude-pane.css").toExternalForm());

    var title = new Label("Claude");
    title.getStyleClass().add("claude-title");
    model.getStyleClass().add("claude-model");
    var spacer = new Region();
    HBox.setHgrow(spacer, Priority.ALWAYS);
    var header = new HBox(6, title, model, spacer,
        Icons.button(FontAwesomeSolid.CLIPBOARD_LIST, "claude-activity", tr("claudePane.activity"),
            showActivity),
        // A pen on a sheet, not a plus: the conversation is replaced, not added to the one open.
        Icons.button(FontAwesomeSolid.EDIT, "claude-new", tr("claudePane.new"),
            this::newConversation),
        Icons.button(FontAwesomeSolid.TERMINAL, "claude-tab", tr("claudePane.openInTab"), openInTab),
        windowButton,
        Icons.button(FontAwesomeSolid.TIMES, "claude-close", tr("claudePane.close"), onClose));
    windowButton.setVisible(false);
    windowButton.setManaged(false);
    header.setAlignment(Pos.CENTER_LEFT);
    header.getStyleClass().add("claude-header");

    messages.getStyleClass().add("claude-messages");
    // One selection at a time, in the message where the user clicks.
    messages.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
      if (event.getButton() == MouseButton.PRIMARY) {
        messages.lookupAll(".markdown").stream()
            .filter(view -> !isInside(event.getPickResult().getIntersectedNode(), view))
            .forEach(view -> ((MarkdownView) view).clearSelection());
      }
    });
    messages.setFillWidth(true);
    welcome = wrapped(tr("claudePane.welcome"), "claude-welcome");
    messages.getChildren().add(welcome);
    scroll.setFitToWidth(true);
    scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
    scroll.getStyleClass().add("claude-scroll");
    // Follows the conversation, unless the user scrolled up to read.
    messages.heightProperty().subscribe((before, after) -> {
      if (after.doubleValue() > before.doubleValue() && (scroll.getVvalue() > 0.97 || busy)) {
        scroll.setVvalue(1);
      }
    });

    var progress = new ProgressIndicator();
    progress.setPrefSize(14, 14);
    var stop = Icons.button(FontAwesomeSolid.STOP, "claude-stop", tr("claudePane.stop"), this::interrupt);
    var working = new Label(tr("claudePane.working"));
    var statusSpacer = new Region();
    HBox.setHgrow(statusSpacer, Priority.ALWAYS);
    status = new HBox(8, progress, working, statusSpacer, stop);
    status.setAlignment(Pos.CENTER_LEFT);
    status.getStyleClass().add("claude-status");
    setBusy(false);

    input.setId("claude-input");
    input.setPromptText(tr("claudePane.prompt"));
    input.setWrapText(true);
    input.setPrefRowCount(3);
    input.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
      boolean plain = !event.isShiftDown() && !event.isShortcutDown() && !event.isAltDown();
      if (event.getCode() == KeyCode.ENTER && (event.isShiftDown() || event.isShortcutDown() || event.isControlDown())) {
        // The TextArea only breaks the line on a bare Enter: with modifiers it does nothing.
        event.consume();
        input.replaceSelection("\n");
      } else if (event.getCode() == KeyCode.ENTER) {
        event.consume();
        send();
      } else if (event.getCode() == KeyCode.UP && plain && onFirstLine() && older()) {
        event.consume();
      } else if (event.getCode() == KeyCode.DOWN && plain && onLastLine() && newer()) {
        event.consume();
      } else if (event.getCode() == KeyCode.ESCAPE && browsed != null) {
        event.consume();
        stopBrowsing(draft);
      }
    });
    input.focusedProperty().subscribe(focused -> {
      if (focused) {
        updateContext();
      }
    });
    context.setId("claude-context");
    context.setSelected(true);
    var send = Icons.button(FontAwesomeSolid.PAPER_PLANE, "claude-send", tr("claudePane.send"), this::send);
    var contextSpacer = new Region();
    HBox.setHgrow(contextSpacer, Priority.ALWAYS);
    var actions = new HBox(8, context, contextSpacer, send);
    actions.setAlignment(Pos.CENTER_LEFT);
    queue.setId("claude-queue");
    queue.getStyleClass().add("claude-queue");
    queue.managedProperty().bind(queue.visibleProperty());
    showQueue();
    var bottom = new VBox(6, status, queue, input, actions);
    bottom.getStyleClass().add("claude-input-area");
    updateContext();

    serverNotice.setId("claude-server-problem");
    serverNotice.setWrapText(true);
    serverNotice.setMinHeight(USE_PREF_SIZE);
    serverNotice.setMaxWidth(Double.MAX_VALUE);
    serverNotice.managedProperty().bind(serverNotice.visibleProperty());
    serverNotice.getStyleClass().add("claude-server-problem");
    updateServerNotice();

    setTop(new VBox(header, serverNotice));
    setCenter(scroll);
    setBottom(bottom);
    setMinWidth(280);
    setPrefWidth(440);
  }

  /**
   * Shows the button that moves the panel to a window of its own, and back beside the tabs.
   */
  public void setOnMoveWindow(Runnable action) {
    windowButton.setOnAction(_ -> action.run());
    windowButton.setVisible(true);
    windowButton.setManaged(true);
  }

  /**
   * Makes the button say where the panel goes, from where it is now.
   */
  public void showInWindow(boolean inWindow) {
    var text = tr(inWindow ? "claudePane.beside" : "claudePane.window");
    windowButton.setGraphic(Icons.icon(inWindow ? FontAwesomeSolid.COLUMNS : FontAwesomeSolid.EXTERNAL_LINK_ALT));
    windowButton.getTooltip().setText(text);
    windowButton.setAccessibleText(text);
  }

  public void focusInput() {
    updateContext();
    updateServerNotice();
    input.requestFocus();
  }

  /**
   * The server can be started, or stopped, in the settings while the panel stays open.
   */
  private void updateServerNotice() {
    var problem = serverProblem.get();
    serverNotice.setText(problem.isEmpty() ? "" : tr("claudePane.serverProblem", problem));
    serverNotice.setVisible(!problem.isEmpty());
  }

  private void updateContext() {
    var tab = activeTab.get();
    context.setVisible(tab.isPresent());
    context.setManaged(tab.isPresent());
    tab.ifPresent(title -> context.setText(tr("claudePane.context", title)));
  }

  private boolean onFirstLine() {
    return input.getText().lastIndexOf('\n', input.getCaretPosition() - 1) < 0;
  }

  private boolean onLastLine() {
    return input.getText().indexOf('\n', input.getCaretPosition()) < 0;
  }

  /**
   * Shows the message sent before the one shown, if there is one.
   */
  private boolean older() {
    if (browsed == null) {
      var entries = history.entries();
      if (entries.isEmpty()) {
        return false;
      }
      browsed = entries;
      browsedIndex = entries.size();
      draft = input.getText();
    }
    if (browsedIndex == 0) {
      return true;
    }
    browsedIndex--;
    show(browsed.get(browsedIndex));
    return true;
  }

  /**
   * Shows the message sent after the one shown, or what the user was writing.
   */
  private boolean newer() {
    if (browsed == null) {
      return false;
    }
    browsedIndex++;
    if (browsedIndex >= browsed.size()) {
      stopBrowsing(draft);
    } else {
      show(browsed.get(browsedIndex));
    }
    return true;
  }

  private void stopBrowsing(String text) {
    browsed = null;
    show(text);
  }

  private void show(String text) {
    input.setText(text);
    input.positionCaret(text.length());
  }

  /**
   * Puts a sent message back in the input, to send it again with changes.
   */
  private void edit(String text) {
    browsed = null;
    show(text);
    input.requestFocus();
  }

  private void send() {
    var text = input.getText().strip();
    if (text.isEmpty()) {
      return;
    }
    browsed = null;
    history.add(text);
    input.clear();
    if (busy) {
      queued.add(text);
      showQueue();
      return;
    }
    submit(text);
  }

  /**
   * Shows the message in the conversation and sends it to Claude.
   */
  private void submit(String text) {
    updateServerNotice();
    updateContext();
    var tab = context.isVisible() && context.isSelected() ? activeTab.get() : Optional.<String>empty();
    var message = tab.map(title -> "[Tessilla: the terminal tab the user is looking at is \"" + title + "\".]\n\n"
        + text).orElse(text);
    messages.getChildren().remove(welcome);
    var bubble = MarkdownView.plain(text);
    bubble.getStyleClass().add("claude-user");
    bubble.setMaxWidth(360);
    var again = new MenuItem(tr("claudePane.edit"));
    again.setOnAction(_ -> edit(text));
    copyable(bubble, () -> selectedOr(bubble), again);
    var row = new HBox(bubble);
    row.setAlignment(Pos.CENTER_RIGHT);
    messages.getChildren().add(row);
    endWriting();
    deliver(message);
    scroll.setVvalue(1);
  }

  /**
   * Shows the messages waiting for Claude to finish, each one with buttons to edit or remove it.
   */
  private void showQueue() {
    queue.getChildren().clear();
    if (!queued.isEmpty()) {
      var title = new Label(tr("claudePane.queued", queued.size()));
      title.getStyleClass().add("claude-queue-title");
      queue.getChildren().add(title);
    }
    for (var text : List.copyOf(queued)) {
      var label = new Label(text.replace('\n', ' '));
      label.getStyleClass().add("claude-queued-text");
      label.setMaxWidth(Double.MAX_VALUE);
      label.setTooltip(new Tooltip(text));
      HBox.setHgrow(label, Priority.ALWAYS);
      var edit = Icons.button(FontAwesomeSolid.PEN, "claude-queued-edit", tr("claudePane.queuedEdit"), () -> {
        queued.remove(text);
        showQueue();
        putBack(text);
      });
      var remove = Icons.button(FontAwesomeSolid.TIMES, "claude-queued-remove", tr("claudePane.queuedRemove"), () -> {
        queued.remove(text);
        showQueue();
      });
      var row = new HBox(4, label, edit, remove);
      row.setAlignment(Pos.CENTER_LEFT);
      row.getStyleClass().add("claude-queued");
      queue.getChildren().add(row);
    }
    queue.setVisible(!queued.isEmpty());
  }

  /**
   * Sends the queued messages as one, as the user wrote them in order.
   */
  private void sendQueue() {
    if (queued.isEmpty()) {
      return;
    }
    var text = String.join("\n\n", queued);
    queued.clear();
    showQueue();
    submit(text);
  }

  /**
   * Puts the queued messages back in the input, when Claude will not go on by itself.
   */
  private void restoreQueue() {
    if (queued.isEmpty()) {
      return;
    }
    var text = String.join("\n\n", queued);
    queued.clear();
    showQueue();
    putBack(text);
  }

  /**
   * Puts the text before what the user is writing, to send it with changes.
   */
  private void putBack(String text) {
    var current = input.getText().strip();
    browsed = null;
    show(current.isEmpty() ? text : text + "\n\n" + current);
    input.requestFocus();
  }

  private void deliver(String message) {
    sent = message;
    interrupted = false;
    signInCard = null;
    try {
      chat.send(message);
      setBusy(true);
    } catch (IOException e) {
      LOG.warn("Could not start Claude", e);
      error(e.getMessage());
    }
  }

  /**
   * The user signed in, in a terminal: sends again the message that Claude could not answer.
   */
  public void signedIn() {
    if (signInCard == null) {
      return;
    }
    var card = signInCard;
    card.getStyleClass().setAll("claude-signed-in");
    card.getChildren().setAll(wrapped(tr("claudePane.signedIn"), "claude-signed-in-title"));
    if (sent != null && !busy) {
      deliver(sent);
    }
  }

  private void interrupt() {
    interrupted = true;
    try {
      chat.interrupt();
    } catch (IOException e) {
      LOG.debug("Could not interrupt Claude", e);
    }
  }

  private void newConversation() {
    chat.restart();
    tools.clear();
    endWriting();
    model.setText("");
    messages.getChildren().setAll(welcome);
    setBusy(false);
    restoreQueue();
    input.requestFocus();
  }

  void handle(Event event) {
    switch (event) {
      case ClaudeChat.Started started -> model.setText(started.model());
      case ClaudeChat.TextDelta delta -> {
        if (writing == null) {
          writing = wrapped("", "claude-writing");
          messages.getChildren().add(writing);
        }
        written.append(delta.text());
        writing.setText(written.toString());
      }
      case ClaudeChat.Text text -> {
        var view = new MarkdownView(text.text());
        view.getStyleClass().add("claude-answer");
        copyable(view, () -> selectedOr(view));
        if (writing != null) {
          messages.getChildren().set(messages.getChildren().indexOf(writing), view);
        } else {
          messages.getChildren().add(view);
        }
        writing = null;
        written.setLength(0);
      }
      case ClaudeChat.ToolUse use when use.name().equals(ClaudeChat.QUESTIONS) -> endWriting();
      case ClaudeChat.ToolUse use -> {
        endWriting();
        var row = new ToolRow(ClaudeChat.toolLabel(use.name()),
            ClaudeChat.toolSummary(use.name(), readable(use.input())));
        tools.put(use.id(), row);
        messages.getChildren().add(row);
      }
      case ClaudeChat.ToolResult result -> {
        var row = tools.get(result.id());
        if (row != null) {
          row.setResult(result.text(), result.failed());
        }
      }
      case ClaudeChat.Permission permission -> {
        endWriting();
        messages.getChildren().add(permission.asksQuestions() ? new QuestionCard(permission)
            : new PermissionCard(permission));
      }
      case ClaudeChat.Failed failed -> {
        endWriting();
        failure = failed.text();
        if (failed.needsSignIn()) {
          signInCard(failed.text());
        } else {
          error(failed.text());
        }
      }
      case ClaudeChat.TurnEnded ended -> {
        endWriting();
        setBusy(false);
        var shown = failure;
        failure = null;
        if (ended.failed() && !ended.text().equals(shown)) {
          if ("error_during_execution".equals(ended.text())) {
            messages.getChildren().add(wrapped(tr("claudePane.stopped"), "claude-note"));
          } else {
            error(ended.text());
          }
        }
        var stopped = interrupted;
        interrupted = false;
        if (ended.failed() || stopped) {
          restoreQueue();
        } else {
          sendQueue();
        }
      }
      case ClaudeChat.Exited exited -> {
        endWriting();
        if (busy || exited.code() != 0) {
          error(exited.errors().isEmpty() ? tr("claudePane.exited", exited.code())
              : tr("claudePane.exited", exited.code()) + "\n" + exited.errors());
        }
        setBusy(false);
        restoreQueue();
      }
    }
  }

  /**
   * Leaves what was written as it is, when nothing will complete it.
   */
  private void endWriting() {
    if (writing != null && written.isEmpty()) {
      messages.getChildren().remove(writing);
    }
    writing = null;
    written.setLength(0);
  }

  private void error(String text) {
    messages.getChildren().remove(welcome);
    messages.getChildren().add(selectable(text, "claude-error"));
  }

  /**
   * Text that the user can select and copy, for example a command to run.
   */
  private static MarkdownView selectable(String text, String style) {
    var view = MarkdownView.plain(text);
    view.getStyleClass().add(style);
    copyable(view, () -> selectedOr(view));
    return view;
  }

  /**
   * Claude Code cannot answer until the user signs in, in a terminal, with a browser.
   */
  private void signInCard(String text) {
    messages.getChildren().remove(welcome);
    var button = new Button(tr("claudePane.signIn"));
    button.setId("claude-sign-in");
    button.getStyleClass().add("default-action");
    button.setOnAction(_ -> signIn.run());
    var buttons = new HBox(button);
    buttons.setAlignment(Pos.CENTER_RIGHT);
    var card = new VBox(8, selectable(text, "claude-error-title"), wrapped(tr("claudePane.signInHelp"), "claude-error-help"),
        buttons);
    card.getStyleClass().add("claude-error-card");
    messages.getChildren().add(card);
    signInCard = card;
  }

  private void setBusy(boolean value) {
    busy = value;
    status.setVisible(value);
    status.setManaged(value);
    input.setPromptText(tr(value ? "claudePane.promptBusy" : "claudePane.prompt"));
  }

  private static Label wrapped(String text, String style) {
    var label = new Label(text);
    label.setWrapText(true);
    label.setMinHeight(USE_PREF_SIZE);
    label.getStyleClass().add(style);
    return label;
  }

  private static boolean isInside(Node node, Node ancestor) {
    for (var current = node; current != null; current = current.getParent()) {
      if (current == ancestor) {
        return true;
      }
    }
    return false;
  }

  /**
   * The selected text, or the whole message.
   */
  private static String selectedOr(MarkdownView view) {
    var selected = view.selectedText();
    return selected.isEmpty() ? view.text() : selected;
  }

  private static void copyable(Node node, Supplier<String> text, MenuItem... more) {
    var copy = new MenuItem(tr("claudePane.copy"));
    copy.setOnAction(_ -> {
      var content = new ClipboardContent();
      content.putString(text.get());
      Clipboard.getSystemClipboard().setContent(content);
    });
    var menu = new ContextMenu(copy);
    menu.getItems().addAll(more);
    node.setOnContextMenuRequested(event -> menu.show(node, event.getScreenX(), event.getScreenY()));
  }

  @Override
  public void close() {
    chat.close();
  }

  /**
   * A tool that Claude used; its result opens with a click.
   */
  private static final class ToolRow extends VBox {

    private final Label state = new Label("…");
    private final TextArea output = new TextArea();
    private final Button toggle = new Button();

    private ToolRow(String name, String summary) {
      getStyleClass().add("claude-tool");
      var label = new Label(name);
      label.getStyleClass().add("claude-tool-name");
      label.setMinWidth(USE_PREF_SIZE);
      var detail = new Label(summary);
      detail.getStyleClass().add("claude-tool-detail");
      detail.setMinWidth(0);
      HBox.setHgrow(detail, Priority.ALWAYS);
      detail.setMaxWidth(Double.MAX_VALUE);
      toggle.setGraphic(Icons.icon(FontAwesomeSolid.CHEVRON_RIGHT));
      toggle.getStyleClass().add("claude-tool-toggle");
      toggle.setDisable(true);
      toggle.setOnAction(_ -> show(!output.isVisible()));
      state.setMinWidth(USE_PREF_SIZE);
      var line = new HBox(6, toggle, state, label, detail);
      line.setAlignment(Pos.CENTER_LEFT);
      output.setEditable(false);
      output.setWrapText(true);
      output.setPrefRowCount(8);
      output.getStyleClass().add("claude-tool-output");
      show(false);
      getChildren().addAll(line, output);
      line.setOnMouseClicked(_ -> {
        if (!toggle.isDisabled()) {
          show(!output.isVisible());
        }
      });
    }

    private void setResult(String text, boolean failed) {
      state.setText(failed ? "✕" : "✓");
      state.getStyleClass().add(failed ? "claude-tool-failed" : "claude-tool-done");
      output.setText(text.length() > MAX_RESULT_CHARS ? text.substring(0, MAX_RESULT_CHARS) + "\n…" : text);
      toggle.setDisable(text.isBlank());
    }

    private void show(boolean shown) {
      output.setVisible(shown);
      output.setManaged(shown);
      toggle.setGraphic(Icons.icon(shown ? FontAwesomeSolid.CHEVRON_DOWN : FontAwesomeSolid.CHEVRON_RIGHT));
    }
  }

  /**
   * Claude waits until the user answers.
   */
  private final class PermissionCard extends VBox {

    private PermissionCard(ClaudeChat.Permission permission) {
      super(8);
      getStyleClass().add("claude-permission");
      var question = wrapped(tr("claudePane.permission", ClaudeChat.toolLabel(permission.tool())),
          "claude-permission-title");
      getChildren().add(question);
      var description = permission.description().isBlank() ? explain(permission.tool()) : permission.description();
      if (!description.isBlank()) {
        getChildren().add(wrapped(description, "claude-permission-description"));
      }
      var text = permission.tool().equals("Bash")
          ? permission.input().path("command").asString("")
          : pretty(readable(permission.input()));
      // A tool without arguments needs no box: an empty one only puzzles.
      if (!text.isBlank()) {
        var detail = new TextArea(text);
        detail.setEditable(false);
        detail.setWrapText(true);
        detail.setPrefRowCount(Math.min(6, Math.max(1, (int) text.lines().count())));
        detail.getStyleClass().add("claude-permission-detail");
        getChildren().add(detail);
      }

      var buttons = new HBox(8);
      buttons.setAlignment(Pos.CENTER_RIGHT);
      var deny = new Button(tr("claudePane.deny"));
      deny.setId("claude-deny");
      var always = new Button(tr("claudePane.allowAlways"));
      always.setId("claude-allow-always");
      var allow = new Button(tr("claudePane.allow"));
      allow.setId("claude-allow");
      allow.getStyleClass().add("default-action");
      buttons.getChildren().add(deny);
      if (permission.canRemember()) {
        buttons.getChildren().add(always);
      }
      buttons.getChildren().add(allow);
      getChildren().add(buttons);
      deny.setOnAction(_ -> decide(permission, Decision.DENY, buttons, tr("claudePane.denied")));
      always.setOnAction(_ -> decide(permission, Decision.ALLOW_ALWAYS, buttons, tr("claudePane.allowedAlways")));
      allow.setOnAction(_ -> decide(permission, Decision.ALLOW, buttons, tr("claudePane.allowed")));
      Platform.runLater(allow::requestFocus);
    }

    private void decide(ClaudeChat.Permission permission, Decision decision, HBox buttons, String outcome) {
      try {
        chat.answer(permission, decision);
        var done = new Label(outcome);
        done.getStyleClass().add(decision == Decision.DENY ? "claude-denied" : "claude-allowed");
        getChildren().set(getChildren().indexOf(buttons), done);
      } catch (IOException e) {
        LOG.warn("Could not answer Claude", e);
        error(e.getMessage());
      }
    }
  }

  /**
   * The tools of Tessilla, for people: Claude Code describes only its own.
   */
  private static final Map<String, String> TESSILLA_TOOLS = Map.ofEntries(
      Map.entry("list_hosts", "claudePane.toolListHosts"),
      Map.entry("connect", "claudePane.toolConnect"),
      Map.entry("disconnect", "claudePane.toolDisconnect"),
      Map.entry("run_command", "claudePane.toolRunCommand"),
      Map.entry("shell_open", "claudePane.toolShellOpen"),
      Map.entry("shell_send", "claudePane.toolShellSend"),
      Map.entry("shell_read", "claudePane.toolShellRead"),
      Map.entry("shell_close", "claudePane.toolShellClose"),
      Map.entry("list_files", "claudePane.toolListFiles"),
      Map.entry("file_info", "claudePane.toolFileInfo"),
      Map.entry("read_file", "claudePane.toolReadFile"),
      Map.entry("write_file", "claudePane.toolWriteFile"),
      Map.entry("edit_file", "claudePane.toolEditFile"),
      Map.entry("make_folder", "claudePane.toolMakeFolder"),
      Map.entry("move_file", "claudePane.toolMoveFile"),
      Map.entry("delete_file", "claudePane.toolDeleteFile"),
      Map.entry("upload", "claudePane.toolUpload"),
      Map.entry("download", "claudePane.toolDownload"),
      Map.entry("open_terminal", "claudePane.toolOpenTerminal"));

  /**
   * What a tool of Tessilla does, or an empty string for other tools.
   */
  static String explain(String tool) {
    var parts = tool.split("__", 3);
    var key = parts.length == 3 && parts[1].equals("tessilla") ? TESSILLA_TOOLS.get(parts[2]) : null;
    return key == null ? "" : tr(key);
  }

  /**
   * The arguments of a tool, with the names of the saved hosts in place of their ids.
   */
  private JsonNode readable(JsonNode input) {
    if (input == null || !input.isObject() || !input.path("host").isString()) {
      return input;
    }
    var name = hostNames.apply(input.path("host").asString());
    if (name.isEmpty()) {
      return input;
    }
    var copy = ((ObjectNode) input).deepCopy();
    copy.put("host", name.get());
    return copy;
  }

  /**
   * The arguments of a tool, one per line.
   */
  static String pretty(JsonNode input) {
    if (input == null || input.isMissingNode() || input.isEmpty()) {
      return "";
    }
    var text = new StringBuilder();
    for (var name : input.propertyNames()) {
      var value = input.get(name);
      text.append(text.isEmpty() ? "" : "\n").append(name).append(": ")
          .append(value.isString() ? value.asString() : value.toString());
    }
    return text.toString();
  }

  /**
   * Questions of Claude with options to click, as in Claude Code. With a single question of a single
   * choice, the click answers; otherwise the user chooses and then answers. Instead of the options,
   * the user can write an answer of their own.
   */
  private final class QuestionCard extends VBox {

    private static final PseudoClass SELECTED = PseudoClass.getPseudoClass("selected");

    private final ClaudeChat.Permission permission;
    /**
     * For each question, the labels chosen and the field for an answer of one's own.
     */
    private final Map<String, List<String>> chosen = new LinkedHashMap<>();
    private final Map<String, TextField> others = new LinkedHashMap<>();
    private final List<Node> controls = new ArrayList<>();
    private final Button send = new Button(tr("claudePane.answer"));
    private final HBox buttons;

    private QuestionCard(ClaudeChat.Permission permission) {
      super(12);
      this.permission = permission;
      getStyleClass().add("claude-question");
      var questions = permission.input().path("questions");
      boolean immediate = questions.size() == 1 && !questions.get(0).path("multiSelect").asBoolean(false);
      for (var question : questions) {
        getChildren().add(question(question, immediate));
      }
      var skip = new Button(tr("claudePane.skip"));
      skip.setId("claude-skip");
      skip.setOnAction(_ -> skip());
      send.setId("claude-answer");
      send.getStyleClass().add("default-action");
      send.setOnAction(_ -> submit());
      buttons = new HBox(8, skip);
      if (!immediate) {
        buttons.getChildren().add(send);
      }
      buttons.setAlignment(Pos.CENTER_RIGHT);
      getChildren().add(buttons);
      update();
    }

    private VBox question(tools.jackson.databind.JsonNode question, boolean immediate) {
      var text = question.path("question").asString("");
      boolean multi = question.path("multiSelect").asBoolean(false);
      var box = new VBox(6);
      var header = question.path("header").asString("");
      if (!header.isBlank()) {
        box.getChildren().add(wrapped(header, "claude-question-header"));
      }
      box.getChildren().add(wrapped(text, "claude-question-title"));
      var selected = new ArrayList<String>();
      chosen.put(text, selected);
      var options = new ArrayList<VBox>();
      var other = new TextField();
      others.put(text, other);
      for (var option : question.path("options")) {
        var label = option.path("label").asString("");
        var description = option.path("description").asString("");
        var row = new VBox(2, wrapped(label, "claude-option-label"));
        if (!description.isBlank()) {
          row.getChildren().add(wrapped(description, "claude-option-description"));
        }
        row.getStyleClass().add("claude-option");
        row.setCursor(javafx.scene.Cursor.HAND);
        row.setOnMouseClicked(event -> {
          if (event.getButton() != MouseButton.PRIMARY || isDisabled()) {
            return;
          }
          if (multi) {
            if (!selected.remove(label)) {
              selected.add(label);
            }
          } else {
            selected.clear();
            selected.add(label);
            other.clear();
          }
          options.forEach(each -> mark(each, selected.contains(((Label) each.getChildren().getFirst()).getText())));
          update();
          if (immediate) {
            submit();
          }
        });
        options.add(row);
        controls.add(row);
      }
      box.getChildren().addAll(options);
      other.setPromptText(tr("claudePane.other"));
      other.getStyleClass().add("claude-other");
      other.textProperty().subscribe(value -> {
        if (!multi && !value.isBlank() && !selected.isEmpty()) {
          selected.clear();
          options.forEach(each -> mark(each, false));
        }
        update();
      });
      other.setOnAction(_ -> {
        if (!send.isDisabled()) {
          submit();
        }
      });
      controls.add(other);
      box.getChildren().add(other);
      return box;
    }

    /**
     * Shows whether an option is chosen, also with a check beside its label.
     */
    private static void mark(VBox option, boolean chosen) {
      option.pseudoClassStateChanged(SELECTED, chosen);
      ((Label) option.getChildren().getFirst()).setGraphic(chosen ? Icons.icon(FontAwesomeSolid.CHECK) : null);
    }

    /**
     * The answer to a question: the options chosen, and what the user wrote.
     */
    private String answer(String question) {
      var parts = new ArrayList<>(chosen.get(question));
      var own = others.get(question).getText().strip();
      if (!own.isEmpty()) {
        parts.add(own);
      }
      return String.join(", ", parts);
    }

    private void update() {
      send.setDisable(chosen.keySet().stream().anyMatch(question -> answer(question).isEmpty()));
    }

    private void submit() {
      var answers = new LinkedHashMap<String, String>();
      chosen.keySet().forEach(question -> answers.put(question, answer(question)));
      try {
        chat.answer(permission, answers);
        done(tr("claudePane.answered"), "claude-allowed");
      } catch (IOException e) {
        LOG.warn("Could not answer Claude", e);
        error(e.getMessage());
      }
    }

    private void skip() {
      try {
        chat.answer(permission, Decision.DENY);
        done(tr("claudePane.skipped"), "claude-denied");
      } catch (IOException e) {
        LOG.warn("Could not answer Claude", e);
        error(e.getMessage());
      }
    }

    /**
     * Leaves the choices visible, but no longer to change.
     */
    private void done(String outcome, String style) {
      controls.forEach(control -> {
        control.setDisable(true);
        control.setCursor(null);
      });
      others.values().stream().filter(field -> field.getText().isBlank()).forEach(field -> {
        field.setVisible(false);
        field.setManaged(false);
      });
      var label = new Label(outcome);
      label.getStyleClass().add(style);
      getChildren().set(getChildren().indexOf(buttons), label);
    }
  }
}
