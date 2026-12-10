package app.tessilla.ui;

import javafx.scene.control.Label;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.slf4j.Logger;

import java.io.IOException;

import static app.tessilla.i18n.Texts.tr;

/**
 * Messages in a colored box with an icon, so that the outcome of an action is easy to notice.
 * A message without text takes no space. The colors are in theme.css.
 */
final class Messages {

    enum Kind {
        SUCCESS(FontAwesomeSolid.CHECK_CIRCLE),
        INFO(FontAwesomeSolid.INFO_CIRCLE),
        WARNING(FontAwesomeSolid.EXCLAMATION_TRIANGLE),
        ERROR(FontAwesomeSolid.EXCLAMATION_CIRCLE);

        private final Ikon icon;

        Kind(Ikon icon) {
            this.icon = icon;
        }

        String styleClass() {
            return "message-" + name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** An action that saves, and can fail because of what the user typed or of the file system. */
    @FunctionalInterface
    interface Saving {
        void run() throws IOException;
    }

    /** Runs a {@link Saving} action and shows what it could not do. See {@link #attempts}. */
    @FunctionalInterface
    interface Attempt {
        void run(Saving action);
    }

    private Messages() {
    }

    /**
     * Returns how a pane runs the actions that save: the label shows what went wrong instead of the
     * failure reaching the handler of the event, which would leave the pane doing nothing without
     * saying why. What the user typed is reported as it is; a refusal of the file system also goes
     * in the log, because it is not the user's fault and they cannot correct it.
     *
     * @param problem  what the log says when the file system refuses
     * @param notSaved key of the text for the same case, filled with the message of the failure
     */
    static Attempt attempts(Label error, Logger log, String problem, String notSaved) {
        return action -> {
            error.setText("");
            try {
                action.run();
            } catch (IllegalArgumentException e) {
                error.setText(e.getMessage());
            } catch (IOException e) {
                log.warn(problem, e);
                error.setText(tr(notSaved, e.getMessage()));
            }
        };
    }

    /** Makes the label a message of the given kind. */
    static <T extends Label> T message(T label, Kind kind) {
        label.getStyleClass().add("message");
        label.setWrapText(true);
        label.setMinHeight(Label.USE_PREF_SIZE);
        label.setMaxWidth(Double.MAX_VALUE);
        var shown = label.textProperty().isNotEmpty();
        label.visibleProperty().bind(shown);
        label.managedProperty().bind(shown);
        setKind(label, kind);
        return label;
    }

    /** For a message whose kind depends on what it says. */
    static void setKind(Label label, Kind kind) {
        for (var other : Kind.values()) {
            label.getStyleClass().remove(other.styleClass());
        }
        label.getStyleClass().add(kind.styleClass());
        label.setGraphic(Icons.icon(kind.icon, "message-icon"));
    }

    /** Shows the text as a message of the given kind. */
    static void show(Label label, Kind kind, String text) {
        setKind(label, kind);
        label.setText(text);
    }
}
