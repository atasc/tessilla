package app.tessilla.ui;

import app.tessilla.terminal.UserPrompts;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Asks the user in a window of its own, for sessions that have no terminal pane, like those opened
 * by an assistant. Each prompt has its own window, which closes when it is answered or cancelled.
 */
public final class WindowPrompts implements UserPrompts {

    private static final double WIDTH = 480;

    private final Supplier<Window> owner;
    private final Consumer<Scene> style;
    private final String titlePrefix;

    /**
     * @param style       gives the window the theme of the others
     * @param titlePrefix shows who is asking, before the title of each window
     */
    public WindowPrompts(Supplier<Window> owner, Consumer<Scene> style, String titlePrefix) {
        this.owner = owner;
        this.style = style;
        this.titlePrefix = titlePrefix;
    }

    @Override
    public CompletableFuture<Optional<List<String>>> ask(Prompt prompt) {
        var result = new CompletableFuture<Optional<List<String>>>();
        Platform.runLater(() -> show(prompt, result));
        return result;
    }

    /** Says who is asking, unless the title already does. */
    String title(Prompt prompt) {
        return prompt.title().contains(titlePrefix) ? prompt.title() : titlePrefix + " — " + prompt.title();
    }

    private void show(Prompt prompt, CompletableFuture<Optional<List<String>>> result) {
        if (result.isDone()) {
            return;
        }
        var form = new PromptForm(prompt, result);
        // The form is made to cover a terminal: here it is the whole window, without the dimmed background.
        form.getStyleClass().add("prompt-window");
        form.setPrefWidth(WIDTH);
        form.getStylesheets().add(TerminalPane.class.getResource("terminal-pane.css").toExternalForm());
        var window = new Stage();
        var parent = owner.get();
        if (parent != null) {
            window.initOwner(parent);
        }
        window.setTitle(title(prompt));
        var scene = new Scene(form);
        style.accept(scene);
        // A scroll pane asks its content for the height of one line of text: the wrapped text needs more.
        form.applyCss();
        form.setPrefHeight(form.heightFor(WIDTH));
        window.setScene(scene);
        window.sizeToScene();
        AppIcon.apply(window);
        // Closing the window refuses, like the button.
        window.setOnHidden(_ -> result.complete(Optional.empty()));
        result.whenComplete((_, _) -> Platform.runLater(() -> {
            form.clear();
            window.close();
        }));
        window.show();
        window.toFront();
        form.focusFirst();
    }
}
