package app.tessilla.assistant;

import app.tessilla.settings.Theme;
import app.tessilla.testing.Fx;
import app.tessilla.ui.Themes;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.*;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class ClaudePaneTest {

  private static final String ANSWER = """
      ## Spazio su dev-5
      
      Il disco è pieno all'**89%**. I file più grandi sono in `/opt`:
      
      | Cartella | Spazio |
      |---|---|
      | /opt/chromium | 2,1G |
      | /root/software | 1,4G |
      
      1. Elimina i vecchi installer
      2. Ruota `catalina.out`
      
      Con [WP-CLI](https://wp-cli.org) o https://wordpress.org/download/.
      
      ```bash
      du -sh /opt/* | sort -h
      ```
      """;

  private static final String DEV_6 = "7f0dd164-f417-4060-b085-13e3db268c27";

  @TempDir
  Path directory;

  private final Themes themes = new Themes();
  private final History history = new History();
  private ClaudePane pane;
  private Stage stage;
  private boolean closed;
  private int signIns;
  private int activities;

  @BeforeAll
  static void startToolkit() throws Exception {
    Fx.start();
  }

  /**
   * Why the server of Tessilla is not running, as the pane reads it.
   */
  private volatile String serverProblem = "";

  /**
   * As in a second instance of Tessilla, which cannot start the server.
   */
  @Test
  void saysWhenClaudeCannotUseTessilla() throws Exception {
    assertFalse(Fx.call(() -> pane.lookup("#claude-server-problem").isVisible()));
    serverProblem = "La porta 47821 è già in uso.";
    Fx.call(() -> {
      pane.focusInput();
      return null;
    });
    assertTrue(Fx.call(() -> pane.lookup("#claude-server-problem").isVisible()));
    assertEquals("Qui Claude non può usare i terminali e gli host di Tessilla. La porta 47821 è già in uso.",
        Fx.call(() -> ((Label) pane.lookup("#claude-server-problem")).getText()));
    Fx.save(Fx.snapshot(pane), "claude-pane-server-problem");

    // Started from the settings meanwhile.
    serverProblem = "";
    Fx.call(() -> {
      pane.focusInput();
      return null;
    });
    assertFalse(Fx.call(() -> pane.lookup("#claude-server-problem").isVisible()));
  }

  @BeforeEach
  void open() throws Exception {
    var fake = new FakeClaude(directory);
    Fx.call(() -> {
      pane = new ClaudePane(listener -> new ClaudeChat(fake.launcher(), listener), history,
          () -> Optional.of("anna@dev-5"), () -> {
      }, () -> signIns++,
          id -> id.equals(DEV_6) ? Optional.of("dev-6") : Optional.empty(), () -> activities++,
          () -> closed = true, () -> serverProblem);
      stage = new Stage();
      stage.setScene(themes.install(new Scene(pane, 460, 760)));
      stage.show();
      return null;
    });
  }

  @AfterEach
  void close() throws Exception {
    Fx.call(() -> {
      pane.close();
      stage.close();
      return null;
    });
  }

  @Test
  void asksBeforeClaudeUsesATool() throws Exception {
    var context = (CheckBox) lookup("#claude-context");
    assertEquals("Indica la scheda attiva: anna@dev-5", Fx.call(context::getText));
    Fx.call(() -> {
      ((TextArea) pane.lookup("#claude-input")).setText("quanto spazio c'è?");
      ((Button) pane.lookup("#claude-send")).fire();
      return null;
    });
    assertTrue(Fx.waitUntil(() -> pane.lookup("#claude-allow") != null, 10_000));
    assertTrue(texts().contains("Claude vuole usare tessilla · run_command"), texts());
    assertTrue(texts().contains("df -h"), texts());
    assertTrue(lookup("#claude-allow-always") != null);
    Fx.save(Fx.snapshot(pane), "claude-pane-permission");

    Fx.call(() -> {
      ((Button) pane.lookup("#claude-allow")).fire();
      return null;
    });
    assertTrue(Fx.waitUntil(() -> texts().contains("Fatto"), 10_000), texts());
    assertTrue(texts().contains("Consentito"));
    assertTrue(Fx.waitUntil(() -> !quietly(() -> pane.lookup("#claude-stop").getParent().isVisible()), 15_000));
    Fx.call(() -> {
      pane.handle(new ClaudeChat.Text(ANSWER));
      return null;
    });
    Fx.save(Fx.snapshot(pane), "claude-pane-answer");
    assertTrue(texts().contains("Spazio su dev-5"));
    assertFalse(texts().contains("## "));
    assertFalse(texts().contains("`"), "Code inside bold text");

    // Drags from the start of the title to the middle of the paragraph, and copies.
    var answer = (MarkdownView) Fx.call(() -> pane.lookupAll(".claude-answer").stream()
        .reduce((first, second) -> second).orElseThrow());
    Fx.call(() -> {
      var title = answer.getChildren().get(0).localToScene(answer.getChildren().get(0).getLayoutBounds());
      var paragraph = answer.getChildren().get(1).localToScene(answer.getChildren().get(1).getLayoutBounds());
      mouse(answer, MouseEvent.MOUSE_PRESSED, title.getMinX() + 1, title.getCenterY());
      mouse(answer, MouseEvent.MOUSE_DRAGGED, paragraph.getMinX() + 60, paragraph.getMinY() + 4);
      mouse(answer, MouseEvent.MOUSE_RELEASED, paragraph.getMinX() + 60, paragraph.getMinY() + 4);
      return null;
    });
    var selected = Fx.call(answer::selectedText);
    assertTrue(selected.startsWith("Spazio su dev-5\nIl disco"), selected);
    Fx.save(Fx.snapshot(pane), "claude-pane-selection");
    Fx.call(() -> {
      Event.fireEvent(answer, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.C, false, true, false, false));
      return Clipboard.getSystemClipboard().getString();
    });
    assertEquals(selected, Fx.call(() -> Clipboard.getSystemClipboard().getString()));
    Fx.call(() -> {
      answer.selectAll();
      return null;
    });
    var all = Fx.call(answer::selectedText);
    assertTrue(all.contains("/opt/chromium") && all.endsWith("du -sh /opt/* | sort -h"), all);
    assertTrue(all.contains("Elimina i vecchi installer"), all);

    // A code block copies with its own button, whatever is selected.
    var copied = Fx.call(() -> {
      var buttons = answer.lookupAll(".md-copy").toArray(Node[]::new);
      ((Button) buttons[buttons.length - 1]).fire();
      return Clipboard.getSystemClipboard().getString();
    });
    assertEquals("du -sh /opt/* | sort -h", copied);

    // The user's own messages can be selected too.
    var mine = (MarkdownView) Fx.call(() -> pane.lookup(".claude-user"));
    Fx.call(() -> {
      mine.selectAll();
      return null;
    });
    assertEquals("quanto spazio c'è?", Fx.call(mine::selectedText));

    // With a terminal scheme, the panel has the colors of the frame of the terminals.
    Fx.call(() -> {
      themes.set(Theme.LIGHT);
      themes.setColors(app.tessilla.settings.ColorSettings.DEFAULT.withScheme(false,
          app.tessilla.terminal.ColorSchemes.community().stream()
              .filter(scheme -> scheme.name().equals("Rose Pine Moon")).findFirst().orElseThrow()));
      pane.lookupAll(".markdown").forEach(view -> ((MarkdownView) view).clearSelection());
      pane.applyCss();
      return null;
    });
    assertEquals(javafx.scene.paint.Color.web("#232136"),
        Fx.call(() -> pane.getBackground().getFills().getFirst().getFill()));
    Fx.save(Fx.snapshot(pane), "claude-pane-scheme");
    Fx.call(() -> {
      themes.setColors(app.tessilla.settings.ColorSettings.DEFAULT);
      return null;
    });
    for (var theme : new Theme[]{Theme.DARK}) {
      Fx.call(() -> {
        themes.set(theme);
        return null;
      });
      Fx.save(Fx.snapshot(pane), "claude-pane-" + theme);
    }
    Fx.call(() -> {
      // Beside the conversation there is also what the assistants have done.
      ((Button) pane.lookup("#claude-activity")).fire();
      ((Button) pane.lookup("#claude-close")).fire();
      return null;
    });
    assertEquals(1, activities);
    assertTrue(closed);
  }

  @Test
  void offersToSignInWhenClaudeCannot() throws Exception {
    var fake = new FakeClaude(directory);
    var starts = fake.starts;
    Fx.call(() -> {
      pane.close();
      pane = new ClaudePane(listener -> new ClaudeChat(fake.launcher(), listener), history,
          Optional::empty, () -> {
      }, () -> signIns++, _ -> Optional.empty(), () -> activities++,
          () -> closed = true, () -> serverProblem);
      stage.getScene().setRoot(pane);
      ((TextArea) pane.lookup("#claude-input")).setText("accedi");
      ((Button) pane.lookup("#claude-send")).fire();
      return null;
    });
    assertTrue(Fx.waitUntil(() -> pane.lookup("#claude-sign-in") != null, 10_000));
    assertTrue(Fx.waitUntil(() -> !quietly(() -> pane.lookup("#claude-stop").getParent().isVisible()), 15_000));
    var text = texts();
    assertEquals(text.indexOf("Not logged in"), text.lastIndexOf("Not logged in"), text);
    Fx.save(Fx.snapshot(pane), "claude-pane-sign-in");
    Fx.call(() -> {
      ((Button) pane.lookup("#claude-sign-in")).fire();
      return null;
    });
    assertEquals(1, signIns);

    // Once signed in, the message goes again by itself, to Claude started again in the same conversation.
    Fx.call(() -> {
      pane.signedIn();
      return null;
    });
    assertTrue(texts().contains("Accesso fatto"), texts());
    assertTrue(Fx.waitUntil(() -> pane.lookup("#claude-allow") != null, 10_000), texts());
    assertTrue(lookup("#claude-sign-in") == null);
    assertEquals(List.of(List.of(), List.of("--resume", "s-1")), starts);
    Fx.save(Fx.snapshot(pane), "claude-pane-signed-in");
  }

  @Test
  void explainsTheToolsOfTessillaWithTheNamesOfTheHosts() throws Exception {
    var nodes = tools.jackson.databind.node.JsonNodeFactory.instance;
    Fx.call(() -> {
      pane.handle(new ClaudeChat.Permission("r1", "mcp__tessilla__list_hosts", nodes.objectNode(), "", null));
      return null;
    });
    assertTrue(texts().contains("Legge l'elenco degli host salvati"), texts());
    // Without arguments, there is no empty box.
    assertEquals(0, Fx.call(() -> pane.lookupAll(".claude-permission-detail").size()));
    Fx.call(() -> {
      var input = nodes.objectNode().put("host", DEV_6);
      pane.handle(new ClaudeChat.ToolUse("t2", "mcp__tessilla__connect", input));
      pane.handle(new ClaudeChat.Permission("r2", "mcp__tessilla__connect", input, "", null));
      return null;
    });
    var text = texts();
    assertTrue(text.contains("host: dev-6") && text.contains("host=dev-6"), text);
    assertFalse(text.contains(DEV_6), text);
    Fx.save(Fx.snapshot(pane), "claude-pane-tessilla-tools");
  }

  private static <T> T quietly(java.util.concurrent.Callable<T> action) {
    try {
      return Fx.call(action);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void bringsBackTheSentMessages() throws Exception {
    history.add("vecchio, da un'altra finestra");
    var input = (TextArea) lookup("#claude-input");
    for (var text : new String[]{"uno", "due\nseconda riga"}) {
      Fx.call(() -> {
        input.setText(text);
        ((Button) pane.lookup("#claude-send")).fire();
        return null;
      });
    }
    assertEquals(List.of("vecchio, da un'altra finestra", "uno", "due\nseconda riga"), history.entries());
    Fx.call(() -> {
      input.setText("bozza");
      input.positionCaret(5);
      return null;
    });
    assertEquals("due\nseconda riga", key(input, KeyCode.UP));
    // On the last line of a message the arrow moves the caret, as in any text.
    assertEquals("due\nseconda riga", key(input, KeyCode.UP));
    Fx.call(() -> {
      input.positionCaret(0);
      return null;
    });
    assertEquals("uno", key(input, KeyCode.UP));
    assertEquals("vecchio, da un'altra finestra", key(input, KeyCode.UP));
    assertEquals("vecchio, da un'altra finestra", key(input, KeyCode.UP));
    assertEquals("uno", key(input, KeyCode.DOWN));
    assertEquals("due\nseconda riga", key(input, KeyCode.DOWN));
    assertEquals("bozza", key(input, KeyCode.DOWN));
    assertEquals("due\nseconda riga", key(input, KeyCode.UP));
    assertEquals("bozza", key(input, KeyCode.ESCAPE));
  }

  @Test
  void queuesWhatTheUserWritesWhileClaudeWorks() throws Exception {
    var input = (TextArea) lookup("#claude-input");
    Fx.call(() -> {
      input.setText("quanto spazio c'è?");
      ((Button) pane.lookup("#claude-send")).fire();
      return null;
    });
    assertTrue(Fx.waitUntil(() -> pane.lookup("#claude-allow") != null, 10_000));
    assertFalse(Fx.call(() -> pane.lookup("#claude-queue").isVisible()));

    for (var text : new String[]{"e su dev-6?", "da togliere", "anche /tmp"}) {
      Fx.call(() -> {
        input.setText(text);
        ((Button) pane.lookup("#claude-send")).fire();
        return null;
      });
    }
    assertEquals("", Fx.call(input::getText));
    assertTrue(Fx.call(() -> pane.lookup("#claude-queue").isVisible()));
    assertEquals(1, Fx.call(() -> pane.lookupAll(".claude-user").size()));
    assertEquals(3, Fx.call(() -> pane.lookupAll(".claude-queued").size()));
    Fx.save(Fx.snapshot(pane), "claude-pane-queue");
    Fx.call(() -> {
      var second = pane.lookupAll(".claude-queued").stream().skip(1).findFirst().orElseThrow();
      ((Button) second.lookup("#claude-queued-remove")).fire();
      return null;
    });
    assertEquals(2, Fx.call(() -> pane.lookupAll(".claude-queued").size()));

    // When Claude finishes, the queued messages go together, in the order they were written.
    Fx.call(() -> {
      ((Button) pane.lookup("#claude-allow")).fire();
      return null;
    });
    assertTrue(Fx.waitUntil(() -> quietly(() -> pane.lookupAll(".claude-user").size() == 2), 15_000), texts());
    assertFalse(Fx.call(() -> pane.lookup("#claude-queue").isVisible()));
    var mine = (MarkdownView) Fx.call(() -> pane.lookupAll(".claude-user").stream()
        .reduce((first, second) -> second).orElseThrow());
    assertEquals("e su dev-6?\n\nanche /tmp", Fx.call(mine::text));
    assertTrue(Fx.call(() -> pane.lookup("#claude-stop").getParent().isVisible()));

    // A message in the queue can go back to the input, to change it.
    Fx.call(() -> {
      input.setText("ancora");
      ((Button) pane.lookup("#claude-send")).fire();
      input.setText("bozza");
      ((Button) pane.lookup("#claude-queued-edit")).fire();
      return null;
    });
    assertEquals("ancora\n\nbozza", Fx.call(input::getText));
    assertFalse(Fx.call(() -> pane.lookup("#claude-queue").isVisible()));
  }

  @Test
  void letsTheUserClickTheOptionsThatClaudeOffers() throws Exception {
    Fx.call(() -> {
      ((CheckBox) pane.lookup("#claude-context")).setSelected(false);
      ((TextArea) pane.lookup("#claude-input")).setText("scegli");
      ((Button) pane.lookup("#claude-send")).fire();
      return null;
    });
    assertTrue(Fx.waitUntil(() -> pane.lookup(".claude-question") != null, 10_000));
    assertTrue(texts().contains("Cosa salvo?"), texts());
    assertTrue(texts().contains("Solo il dump di MySQL"), texts());
    assertFalse(texts().contains("AskUserQuestion"), "No row for the tool: the card is enough");
    var answer = (Button) lookup("#claude-answer");
    assertTrue(Fx.call(answer::isDisabled));

    // One option for the first question, two for the second, which allows more.
    for (var label : new String[]{"Database", "Tutto", "S3", "Locale"}) {
      Fx.call(() -> {
        var option = pane.lookupAll(".claude-option").stream()
            .filter(node -> ((Label) ((javafx.scene.layout.VBox) node).getChildren().getFirst()).getText().equals(label))
            .findFirst().orElseThrow();
        var bounds = option.localToScene(option.getLayoutBounds());
        Event.fireEvent(option, new MouseEvent(MouseEvent.MOUSE_CLICKED, bounds.getCenterX(), bounds.getCenterY(),
            0, 0, MouseButton.PRIMARY, 1, false, false, false, false, false, false, false, false, false, true, null));
        return null;
      });
    }
    assertEquals(3, Fx.call(() -> pane.lookupAll(".claude-option").stream()
        .filter(node -> node.getPseudoClassStates().stream().anyMatch(state -> state.getPseudoClassName().equals("selected")))
        .count()));
    assertFalse(Fx.call(answer::isDisabled));
    Fx.save(Fx.snapshot(pane), "claude-pane-question");
    Fx.call(() -> {
      answer.fire();
      return null;
    });
    assertTrue(Fx.waitUntil(() -> texts().contains("Scelto answers:{Cosa salvo?:Tutto,Dove?:S3, Locale}"), 10_000),
        texts());
    assertTrue(texts().contains("Risposto"), texts());
    assertTrue(lookup("#claude-answer") == null);
  }

  /**
   * Presses a key in the input, and gives its text after.
   */
  private static String key(TextArea input, KeyCode code) throws Exception {
    return Fx.call(() -> {
      Event.fireEvent(input, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false));
      return input.getText();
    });
  }

  private static void mouse(Node target, javafx.event.EventType<MouseEvent> type, double sceneX, double sceneY) {
    Event.fireEvent(target, new MouseEvent(type, sceneX, sceneY, sceneX, sceneY, MouseButton.PRIMARY, 1,
        false, false, false, false, true, false, false, false, false, false, null));
  }

  private Node lookup(String id) throws Exception {
    return Fx.call(() -> pane.lookup(id));
  }

  /**
   * All the text in the panel, in order.
   */
  private String texts() {
    return quietly(() -> pane.lookupAll("*").stream().map(node -> switch (node) {
      case Label label -> label.getText();
      case TextArea area -> area.getText();
      case TextFlow flow -> flow.getChildren().stream().map(child -> child instanceof Text text ? text.getText() : "")
          .collect(Collectors.joining());
      default -> "";
    }).filter(text -> text != null && !text.isEmpty()).collect(Collectors.joining("\n")));
  }
}
