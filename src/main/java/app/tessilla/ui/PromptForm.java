package app.tessilla.ui;

import app.tessilla.terminal.UserPrompts;
import app.tessilla.terminal.UserPrompts.Prompt;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static app.tessilla.i18n.Texts.tr;

/**
 * Covers a terminal while its session waits for the user.
 */
final class PromptForm extends StackPane {

  private final CompletableFuture<Optional<List<String>>> result;
  private final List<TextField> fields = new ArrayList<>();
  private final Button accept;
  private final Button refuse = new Button(tr("common.cancel"));
  private final VBox card;

  PromptForm(Prompt prompt, CompletableFuture<Optional<List<String>>> result) {
    this.result = result;
    accept = new Button(prompt.accept());
    accept.setOnAction(_ -> accept());
    refuse.setOnAction(_ -> result.complete(Optional.empty()));
    accept.setMinWidth(USE_PREF_SIZE);
    refuse.setMinWidth(USE_PREF_SIZE);

    card = new VBox(label(prompt.title(), "prompt-title"));
    if (!prompt.message().isBlank()) {
      card.getChildren().add(label(prompt.message(), "prompt-message"));
    }
    if (!prompt.command().isEmpty()) {
      // Not among the fields to fill in: it can only be selected and copied.
      var command = new TextField(prompt.command());
      command.setEditable(false);
      command.setAccessibleText(tr("promptForm.command"));
      command.getStyleClass().add("prompt-command");
      card.getChildren().addAll(label(tr("promptForm.command"), "prompt-label"), command);
    }
    for (var field : prompt.fields()) {
      var input = field.secret() ? new PasswordField() : new TextField();
      input.setAccessibleText(field.label());
      input.setOnAction(_ -> next(input));
      fields.add(input);
      card.getChildren().addAll(label(field.label(), "prompt-label"), input);
    }
    if (!prompt.finger().isEmpty()) {
      var finger = label(prompt.finger(), "prompt-finger");
      finger.setId("prompt-finger");
      finger.setGraphic(Icons.icon(FontAwesomeSolid.FINGERPRINT, "prompt-finger-icon"));
      finger.setGraphicTextGap(10);
      card.getChildren().add(finger);
    }
    if (!prompt.alternative().isEmpty()) {
      // On a row of its own, away from the button that accepts, and within reach in a narrow pane.
      var alternative = new Button(prompt.alternative());
      alternative.setId("prompt-alternative");
      alternative.setMinWidth(USE_PREF_SIZE);
      alternative.setOnAction(_ -> result.complete(Optional.of(UserPrompts.ALTERNATIVE)));
      var row = new HBox(alternative);
      row.getStyleClass().add("prompt-alternative");
      card.getChildren().add(row);
    }
    var buttons = new HBox(refuse, accept);
    buttons.setAlignment(Pos.CENTER_RIGHT);
    buttons.getStyleClass().add("prompt-buttons");
    card.getChildren().add(buttons);
    card.getStyleClass().add("prompt-card");
    card.setMinHeight(Region.USE_PREF_SIZE);
    card.setMaxSize(480, Region.USE_PREF_SIZE);

    // In a small pane the buttons must still be reachable.
    var scroll = new ScrollPane(new StackPane(card));
    scroll.setFitToWidth(true);
    scroll.setFitToHeight(true);
    scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
    getChildren().add(scroll);
    getStyleClass().add("prompt-form");
    addEventHandler(KeyEvent.KEY_PRESSED, event -> {
      if (event.getCode() == KeyCode.ESCAPE) {
        event.consume();
        result.complete(Optional.empty());
      }
    });
  }

  /**
   * The height that shows the whole question when the form is this wide, without scrolling.
   */
  double heightFor(double width) {
    var insets = getInsets();
    double cardWidth = Math.min(card.getMaxWidth(), width - insets.getLeft() - insets.getRight());
    return Math.ceil(card.prefHeight(cardWidth) + insets.getTop() + insets.getBottom());
  }

  /**
   * Focuses the first field. A confirmation starts on the button that refuses, the safe choice.
   */
  void focusFirst() {
    // The content of a scroll pane joins the scene, and can get the focus, only once its skin exists.
    applyCss();
    Node first = fields.isEmpty() ? refuse : fields.getFirst();
    first.requestFocus();
  }

  /**
   * Forgets what was typed.
   */
  void clear() {
    fields.forEach(TextField::clear);
  }

  private void next(TextField current) {
    int index = fields.indexOf(current) + 1;
    if (index < fields.size()) {
      fields.get(index).requestFocus();
    } else {
      accept();
    }
  }

  private void accept() {
    result.complete(Optional.of(fields.stream().map(TextField::getText).toList()));
  }

  private static Label label(String text, String style) {
    var label = new Label(text);
    label.setWrapText(true);
    label.setMinHeight(Region.USE_PREF_SIZE);
    label.getStyleClass().add(style);
    return label;
  }
}
