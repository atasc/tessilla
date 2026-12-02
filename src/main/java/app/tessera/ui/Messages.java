package app.tessera.ui;

import javafx.scene.control.Label;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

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

    private Messages() {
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
