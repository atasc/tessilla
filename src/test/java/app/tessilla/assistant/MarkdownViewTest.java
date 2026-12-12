package app.tessilla.assistant;

import javafx.scene.control.TextArea;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class MarkdownViewTest {

  @Test
  void showsTheMarkdownOfClaude() {
    var nodes = MarkdownView.render("""
        # Titolo
        Una riga
        che continua, con **grassetto**, `codice` e *corsivo*.
        
        - primo
          - dentro
        3. terzo
        
        ```sh
        df -h
        du -sh /opt
        ```
        | A | Bi |
        |---|----|
        | x | yy |
        > citazione
        """);
    assertEquals(List.of("md-heading", "md-paragraph", "md-item", "md-item", "md-item", "code", "code", "md-quote"),
        nodes.stream().map(node -> node.getStyleClass().contains("md-code-box") ? "code" : node.getStyleClass().getFirst()).toList());
    var paragraph = (TextFlow) nodes.get(1);
    assertEquals("Una riga che continua, con grassetto, codice e corsivo.", text(paragraph));
    assertEquals(List.of("md-text", "md-bold", "md-text", "md-code", "md-text", "md-italic", "md-text"),
        paragraph.getChildren().stream().map(node -> node.getStyleClass().getFirst()).toList());
    assertEquals("•  dentro", text((TextFlow) nodes.get(3)));
    assertEquals("3.  terzo", text((TextFlow) nodes.get(4)));
    assertEquals("df -h\ndu -sh /opt", code(nodes.get(5)).getText());
    assertEquals("A  Bi\n─────\nx  yy", code(nodes.get(6)).getText());
  }

  @Test
  void showsCodeInsideBoldText() {
    var flow = (TextFlow) MarkdownView.render("1. **`/root/software`, ~2G**: vecchi").getFirst();
    assertEquals("1.  /root/software, ~2G: vecchi", text(flow));
    assertEquals(List.of(List.of("md-mark"), List.of("md-code", "md-bold"), List.of("md-bold"), List.of("md-text")),
        flow.getChildren().stream().map(node -> List.copyOf(node.getStyleClass())).toList());
  }

  @Test
  void showsAnUnfinishedCodeBlock() {
    var nodes = MarkdownView.render("Prima\n```\nls");
    assertEquals("ls", code(nodes.get(1)).getText());
  }

  @Test
  void opensTheAddressesAndTheFilesOfThisComputer() throws Exception {
    // In the home, where Claude works: /opt or /etc are usually those of the hosts.
    var report = java.nio.file.Files.createTempFile(ClaudeCode.home(), "analisi-", ".md");
    report.toFile().deleteOnExit();
    var opened = new java.util.ArrayList<String>();
    var before = MarkdownView.opener;
    MarkdownView.opener = opened::add;
    try {
      var flow = (TextFlow) MarkdownView.render("Salvato in `" + report + "`, non in `/root/analisi.md` né `/tmp`. "
          + "Vedi https://wp-cli.org/it/. e la [guida](https://make.wordpress.org/cli/) **o https://x.io**").getFirst();
      var links = flow.getChildren().stream().filter(node -> node.getStyleClass().contains("md-link"))
          .map(node -> ((Text) node).getText()).toList();
      assertEquals(List.of(report.toString(), "https://wp-cli.org/it/", "guida", "https://x.io"), links);
      assertEquals("Salvato in " + report + ", non in /root/analisi.md né /tmp. Vedi https://wp-cli.org/it/. e la guida o https://x.io",
          text(flow));
      for (var node : flow.getChildren()) {
        if (node.getStyleClass().contains("md-link")) {
          javafx.event.Event.fireEvent(node, new javafx.scene.input.MouseEvent(
              javafx.scene.input.MouseEvent.MOUSE_CLICKED, 0, 0, 0, 0, javafx.scene.input.MouseButton.PRIMARY, 1,
              false, false, false, false, false, false, false, false, false, true, null));
        }
      }
      assertEquals(List.of(report.toString(), "https://wp-cli.org/it/", "https://make.wordpress.org/cli/",
          "https://x.io"), opened);
    } finally {
      MarkdownView.opener = before;
      java.nio.file.Files.deleteIfExists(report);
    }
  }

  /**
   * The text of a code block, beside its button to copy it.
   */
  private static TextArea code(javafx.scene.Node box) {
    return assertInstanceOf(TextArea.class, ((javafx.scene.layout.HBox) box).getChildren().getFirst());
  }

  private static String text(TextFlow flow) {
    return flow.getChildren().stream().map(node -> ((Text) node).getText()).collect(Collectors.joining());
  }
}
