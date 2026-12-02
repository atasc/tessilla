package app.tessera.ui;

import app.tessera.files.OperationLog;
import app.tessera.files.RemoteFile;
import app.tessera.files.RemoteFiles;
import app.tessera.files.RemoteText;
import app.tessera.settings.EditorSettings;
import app.tessera.storage.PrivateFile;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;

import static app.tessera.i18n.Texts.tr;

/** Edits a remote text file, in place of the lists. Use on the JavaFX thread only. */
final class TextEditorPane extends VBox {

    private static final KeyCombination SAVE = new KeyCodeCombination(KeyCode.S, KeyCombination.CONTROL_DOWN);

    private final FilesPane files;
    private final FileDialogs dialogs;
    private final Runnable onSaved;
    private final TextArea area = new TextArea();
    private final Label title = new Label();
    private final Label status = new Label();
    private final Button save = button(tr("common.save"), "editor-save", () -> save(false));

    private RemoteText file;
    private boolean saving;

    /**
     * @param settings how the text is shown
     * @param onSaved  called after each time the file is saved
     * @param onClose called when the user closes the editor, after any question
     * @throws IllegalArgumentException if the editor would change some characters of the text
     */
    TextEditorPane(FilesPane files, FileDialogs dialogs, RemoteText file, EditorSettings settings, Runnable onSaved,
                   Runnable onClose) {
        super(6);
        this.files = files;
        this.dialogs = dialogs;
        this.file = file;
        this.onSaved = onSaved;
        area.setText(file.text());
        if (!area.getText().equals(file.text())) {
            throw new IllegalArgumentException(tr("textEditorPane.badCharacters"));
        }
        area.setId("editor-text");
        area.getStyleClass().add("editor-text");
        area.setWrapText(settings.wrapLines());
        var family = settings.fontFamily().isEmpty() ? "" : " -fx-font-family: \"" + cssText(settings.fontFamily())
                + "\";";
        area.setStyle("-fx-font-size: " + settings.fontSize() + "px;" + family);
        // The width of tabs belongs to the text inside the area, which only a style sheet can reach.
        var tabs = ".text-area .text { -fx-tab-size: " + settings.tabSize() + "; }";
        area.getStylesheets().add("data:text/css;base64,"
                + Base64.getEncoder().encodeToString(tabs.getBytes(StandardCharsets.UTF_8)));
        area.positionCaret(0);
        area.textProperty().subscribe((_, _) -> update());
        VBox.setVgrow(area, Priority.ALWAYS);

        title.getStyleClass().add("side-title");
        title.setMinWidth(0);
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        status.setId("editor-status");
        var bar = new HBox(6, title, status, save,
                button(tr("textEditorPane.saveCopy"), "editor-copy", this::saveCopy),
                button(tr("common.close"), "editor-close", () -> {
                    if (confirmLosingText()) {
                        onClose.run();
                    }
                }));
        bar.setAlignment(Pos.CENTER_LEFT);
        getChildren().addAll(bar, area);
        addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (SAVE.match(event)) {
                event.consume();
                if (!save.isDisabled()) {
                    save(false);
                }
            }
        });
        update();
    }

    @Override
    public void requestFocus() {
        area.requestFocus();
    }

    boolean hasUnsavedText() {
        return !area.getText().equals(file.text());
    }

    /** Returns whether the text can be thrown away, asking if it was not saved. */
    boolean confirmLosingText() {
        return !hasUnsavedText() || dialogs.confirm(
                tr("textEditorPane.confirmLosing", RemoteFile.visible(file.path())), tr("textEditorPane.lose"));
    }

    private void save(boolean anyway) {
        var text = area.getText();
        var current = file;
        saving = true;
        update();
        files.request(remote -> save(remote, current, text, anyway), saved -> {
            saving = false;
            if (saved.isPresent()) {
                // What was typed in the meantime is still to be saved.
                file = saved.get();
                onSaved.run();
            }
            update();
            if (saved.isEmpty() && dialogs.confirm(tr("textEditorPane.confirmReplace",
                    RemoteFile.visible(current.path())), tr("textEditorPane.replace"))) {
                save(true);
            }
        }, problem -> {
            saving = false;
            update();
            files.showProblem(tr("textEditorPane.problem", problem));
        });
    }

    /** Also works without a connection, so the text is never lost. */
    private void saveCopy() {
        var name = file.path().substring(file.path().lastIndexOf('/') + 1);
        dialogs.chooseSaveFile(name).ifPresent(target -> {
            try {
                // Only for the user: on the server, maybe only root can read this text.
                PrivateFile.replace(target, file.encode(area.getText()));
                files.showProblem("");
                status.setText(tr("textEditorPane.copySaved"));
            } catch (IOException e) {
                files.showProblem(tr("textEditorPane.copyNotSaved", e.getMessage()));
            }
        });
    }

    private void update() {
        boolean unsaved = hasUnsavedText();
        title.setText(RemoteFile.visible(file.path()));
        status.setText(saving ? tr("textEditorPane.saving") : unsaved ? tr("textEditorPane.unsaved") : "");
        save.setDisable(saving || !unsaved);
    }

    /** A font name inside CSS quotes. */
    private static String cssText(String name) {
        return name.replace("\\", "").replace("\"", "");
    }

    private static Button button(String text, String id, Runnable action) {
        var button = new Button(text);
        button.setId(id);
        button.setMinWidth(USE_PREF_SIZE);
        button.setOnAction(_ -> action.run());
        return button;
    }

    /** Saving does nothing if someone else has changed the file. */
    private Optional<RemoteText> save(RemoteFiles remote, RemoteText text, String contents, boolean anyway)
            throws IOException {
        var operation = files.log().start(tr("textEditorPane.saveFile"), text.path());
        var outcome = OperationLog.Outcome.FAILED;
        var detail = tr("textEditorPane.failed");
        try {
            var saved = text.save(remote, contents, anyway);
            outcome = saved.isPresent() ? OperationLog.Outcome.DONE : OperationLog.Outcome.SKIPPED;
            detail = saved.isPresent() ? "" : tr("textEditorPane.changed");
            return saved;
        } catch (IOException | RuntimeException e) {
            detail = e.getMessage() == null ? detail : e.getMessage();
            throw e;
        } finally {
            operation.end(outcome, detail);
        }
    }
}
