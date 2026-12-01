package app.tessera.ui;

import app.tessera.files.OperationLog;
import app.tessera.files.RemoteFile;
import app.tessera.files.RemoteFiles;
import app.tessera.files.RemoteText;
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
import java.util.Optional;

/** Edits a remote text file, in place of the lists. Use on the JavaFX thread only. */
final class TextEditorPane extends VBox {

    private static final KeyCombination SAVE = new KeyCodeCombination(KeyCode.S, KeyCombination.CONTROL_DOWN);

    private final FilesPane files;
    private final FileDialogs dialogs;
    private final Runnable onSaved;
    private final TextArea area = new TextArea();
    private final Label title = new Label();
    private final Label status = new Label();
    private final Button save = button("Salva", "editor-save", () -> save(false));

    private RemoteText file;
    private boolean saving;

    /**
     * @param onSaved called after each time the file is saved
     * @param onClose called when the user closes the editor, after any question
     * @throws IllegalArgumentException if the editor would change some characters of the text
     */
    TextEditorPane(FilesPane files, FileDialogs dialogs, RemoteText file, Runnable onSaved, Runnable onClose) {
        super(6);
        this.files = files;
        this.dialogs = dialogs;
        this.file = file;
        this.onSaved = onSaved;
        area.setText(file.text());
        if (!area.getText().equals(file.text())) {
            throw new IllegalArgumentException("Il file contiene caratteri che l'editor non può conservare");
        }
        area.setId("editor-text");
        area.getStyleClass().add("editor-text");
        area.positionCaret(0);
        area.textProperty().subscribe((_, _) -> update());
        VBox.setVgrow(area, Priority.ALWAYS);

        title.getStyleClass().add("side-title");
        title.setMinWidth(0);
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        status.setId("editor-status");
        var bar = new HBox(6, title, status, save,
                button("Salva una copia…", "editor-copy", this::saveCopy),
                button("Chiudi", "editor-close", () -> {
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
        return !hasUnsavedText() || dialogs.confirm("Le modifiche a " + RemoteFile.visible(file.path())
                + " non sono state salvate. Perderle?", "Perdi le modifiche");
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
            if (saved.isEmpty() && dialogs.confirm("Qualcuno ha modificato o eliminato "
                    + RemoteFile.visible(current.path()) + " dopo che l'hai aperto. Sostituirlo con il tuo testo? "
                    + "Le altre modifiche andranno perse.", "Sostituisci")) {
                save(true);
            }
        }, problem -> {
            saving = false;
            update();
            files.showProblem("Salvataggio non riuscito: " + problem);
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
                status.setText("Copia salvata");
            } catch (IOException e) {
                files.showProblem("Copia non salvata: " + e.getMessage());
            }
        });
    }

    private void update() {
        boolean unsaved = hasUnsavedText();
        title.setText(RemoteFile.visible(file.path()));
        status.setText(saving ? "Salvataggio…" : unsaved ? "Non salvato" : "");
        save.setDisable(saving || !unsaved);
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
        var operation = files.log().start("Salva file", text.path());
        var outcome = OperationLog.Outcome.FAILED;
        var detail = "Salvataggio non riuscito";
        try {
            var saved = text.save(remote, contents, anyway);
            outcome = saved.isPresent() ? OperationLog.Outcome.DONE : OperationLog.Outcome.SKIPPED;
            detail = saved.isPresent() ? "" : "qualcuno ha modificato o eliminato il file";
            return saved;
        } catch (IOException | RuntimeException e) {
            detail = e.getMessage() == null ? detail : e.getMessage();
            throw e;
        } finally {
            operation.end(outcome, detail);
        }
    }
}
