package app.tessilla.plugin.api;

import javafx.scene.Scene;
import javafx.stage.Window;

/** Dialogs and windows that look like those of Tessilla. Use them on the JavaFX thread only. */
public interface Dialogs {

    /**
     * Asks a question and waits for the answer.
     *
     * @param action the text of the button that goes on, like "Delete"
     * @return whether the user chose it
     */
    boolean confirm(Window owner, String question, String action);

    /** Shows a problem and waits until the user closes it. */
    void showError(Window owner, String header, String details);

    /** Gives a scene of the plugin the theme of Tessilla, which follows its changes. */
    Scene style(Scene scene);
}
