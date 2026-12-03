package app.tessera.ui;

import app.tessera.terminal.UserPrompts;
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

    private void show(Prompt prompt, CompletableFuture<Optional<List<String>>> result) {
        if (result.isDone()) {
            return;
        }
        var form = new PromptForm(prompt, result);
        form.getStylesheets().add(TerminalPane.class.getResource("terminal-pane.css").toExternalForm());
        var window = new Stage();
        var parent = owner.get();
        if (parent != null) {
            window.initOwner(parent);
        }
        window.setTitle(titlePrefix + " — " + prompt.title());
        var scene = new Scene(form, 520, 360);
        style.accept(scene);
        window.setScene(scene);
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
