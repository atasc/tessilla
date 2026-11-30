package app.tessera.ui;

import app.tessera.terminal.UserPrompts.Prompt;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Covers a terminal while its session waits for the user. */
final class PromptForm extends StackPane {

    private final CompletableFuture<Optional<List<String>>> result;
    private final List<TextField> fields = new ArrayList<>();
    private final Button accept;
    private final Button refuse = new Button("Annulla");

    PromptForm(Prompt prompt, CompletableFuture<Optional<List<String>>> result) {
        this.result = result;
        accept = new Button(prompt.accept());
        accept.setOnAction(_ -> accept());
        refuse.setOnAction(_ -> result.complete(Optional.empty()));
        accept.setMinWidth(USE_PREF_SIZE);
        refuse.setMinWidth(USE_PREF_SIZE);

        var card = new VBox(label(prompt.title(), "prompt-title"));
        if (!prompt.message().isBlank()) {
            card.getChildren().add(label(prompt.message(), "prompt-message"));
        }
        for (var field : prompt.fields()) {
            var input = field.secret() ? new PasswordField() : new TextField();
            input.setAccessibleText(field.label());
            input.setOnAction(_ -> next(input));
            fields.add(input);
            card.getChildren().addAll(label(field.label(), "prompt-label"), input);
        }
        var buttons = new HBox(refuse, accept);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        buttons.getStyleClass().add("prompt-buttons");
        card.getChildren().add(buttons);
        card.getStyleClass().add("prompt-card");
        card.setMaxSize(480, Region.USE_PREF_SIZE);

        getChildren().add(card);
        getStyleClass().add("prompt-form");
        addEventHandler(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                event.consume();
                result.complete(Optional.empty());
            }
        });
    }

    /** Focuses the first field. A confirmation starts on the button that refuses, the safe choice. */
    void focusFirst() {
        Node first = fields.isEmpty() ? refuse : fields.getFirst();
        first.requestFocus();
    }

    /** Forgets what was typed. */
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
