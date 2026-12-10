package app.tessilla.ui;

import app.tessilla.mcp.McpActivity;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.function.Consumer;

import static app.tessilla.i18n.Texts.tr;

/**
 * Shows what assistants do, while they do it. There is one window, which stays open on its own, so
 * it can be watched while the assistant works.
 */
public final class ActivityWindow {

    private final McpActivity activity;
    private final Consumer<Scene> style;
    private Stage window;

    /** @param style gives the window the theme of the others */
    public ActivityWindow(McpActivity activity, Consumer<Scene> style) {
        this.activity = activity;
        this.style = style;
    }

    public void show(Window owner) {
        if (window != null) {
            window.toFront();
            window.requestFocus();
            return;
        }
        var stage = new Stage();
        var pane = new OperationLogPane(activity.log(), tr("activityWindow.title"), stage::close);
        pane.setId("mcp-activity");
        pane.setActive(true);
        var root = new BorderPane(pane);
        if (activity.file() != null) {
            var file = new Label(tr("activityWindow.file", activity.file()));
            file.setId("mcp-activity-file");
            file.setWrapText(true);
            BorderPane.setMargin(file, new Insets(6, 0, 0, 0));
            root.setBottom(file);
        }
        root.setPadding(new Insets(10));
        root.getStyleClass().add("files-pane");
        root.getStylesheets().add(TerminalPane.class.getResource("terminal-pane.css").toExternalForm());
        var scene = new Scene(root, 1000, 480);
        style.accept(scene);
        stage.setScene(scene);
        stage.setTitle(tr("activityWindow.title"));
        if (owner != null) {
            // Not owned by it, so it stays open when the settings are closed.
            stage.setX(owner.getX() + 40);
            stage.setY(owner.getY() + 40);
        }
        AppIcon.apply(stage);
        stage.setOnHidden(_ -> {
            pane.setActive(false);
            window = null;
        });
        window = stage;
        stage.show();
    }

    /** Closes the window, if it is open. */
    public void close() {
        if (window != null) {
            window.close();
        }
    }
}
