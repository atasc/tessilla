package app.tessilla.assistant;

import app.tessilla.plugin.api.*;
import javafx.application.Platform;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static app.tessilla.assistant.Strings.tr;

/**
 * Claude in Tessilla: a conversation beside the tabs of each window, and Claude Code in a tab. Both
 * reach the hosts of Tessilla through its MCP server.
 */
public final class AssistantPlugin implements TessillaPlugin {

  private static final Logger LOG = LoggerFactory.getLogger(AssistantPlugin.class);

  private AssistantServer assistants;
  private Dialogs dialogs;
  private ClaudeCode claude;
  private History history;
  /**
   * The conversations, one for each window that opened one.
   */
  private final Map<AppWindow, PanelPlace> places = new HashMap<>();

  @Override
  public void start(PluginContext context) throws IOException {
    Strings.use(context.texts());
    assistants = context.assistants();
    dialogs = context.dialogs();
    var store = context.store();
    var state = store.stateFolder();
    moveOldFiles(state);
    history = new History(state.resolve("history.json"), store::writePrivately);
    claude = ClaudeCode.ofUser(state, assistants::running, store,
        () -> new ClaudeCode.Choice(assistants.model(), assistants.effort()));
    var toggle = context.commands().register("toggle", tr("command.toggle"), "Ctrl+Shift+B", this::toggle);
    context.toolbar().add(toggle, "✦");
    context.sessions().restore(ClaudeCode.KEY, claude::program);
  }

  @Override
  public void stop() {
    places.values().forEach(PanelPlace::close);
    places.clear();
  }

  /**
   * Shows the conversation of a window, beside its tabs or in a window of its own, or moves the
   * keyboard to it. When the keyboard is already there, hides it: the conversation goes on, and
   * comes back.
   */
  private void toggle(AppWindow window) {
    var place = places.get(window);
    if (place == null) {
      offerServer(window.stage());
      var pane = new ClaudePane(claude::chat, history, window::focusedTitle,
          () -> window.openTab(claude.program()), () -> signIn(window),
          assistants::hostName, assistants::showActivity, () -> places.get(window).hide(),
          assistants::problem);
      place = new PanelPlace(window, pane, dialogs::style);
      places.put(window, place);
      window.onClose(() -> {
        var closed = places.remove(window);
        if (closed != null) {
          closed.close();
        }
      });
    }
    place.toggle();
  }

  /**
   * Signs in to Claude in a tab, which closes when it worked: the panel goes on by itself.
   */
  private void signIn(AppWindow window) {
    var tab = new AtomicReference<AppWindow.Tab>();
    tab.set(window.openTab(claude.signIn(() -> Platform.runLater(() -> {
      tab.get().close();
      var place = places.get(window);
      if (place != null) {
        place.pane().signedIn();
      }
    }))));
  }

  /**
   * Without the server Claude cannot use the hosts, so this offers to start it.
   */
  private void offerServer(Stage owner) {
    if (!assistants.enabled() && dialogs.confirm(owner, tr("claudeCode.enableServer"), tr("claudeCode.enable"))) {
      try {
        assistants.enable();
      } catch (IOException e) {
        LOG.warn("Could not save the settings of the MCP server", e);
      }
      if (!assistants.problem().isEmpty()) {
        dialogs.showError(owner, tr("claudeCode.serverProblem"), assistants.problem());
      }
    }
  }

  /**
   * Before it was a plugin, the panel kept its files in the state folder of Tessilla, two levels
   * above its own ({@code plugins/assistant}). The history moves here; the configurations for the
   * server, which hold its token and are written again each time, are deleted.
   */
  static void moveOldFiles(Path state) {
    var old = state.getParent().getParent();
    try {
      var history = old.resolve("claude-history.json");
      if (Files.exists(history) && !Files.exists(state.resolve("history.json"))) {
        Files.move(history, state.resolve("history.json"));
      }
      Files.deleteIfExists(old.resolve("claude-mcp.json"));
      Files.deleteIfExists(old.resolve("claude-panel-mcp.json"));
    } catch (IOException e) {
      LOG.warn("Could not move the files of the panel of Claude", e);
    }
  }
}
