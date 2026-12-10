package app.tessilla.ui;

import app.tessilla.settings.TerminalColors;
import javafx.geometry.Insets;
import javafx.scene.control.Label;
import javafx.scene.layout.Background;
import javafx.scene.layout.BackgroundFill;
import javafx.scene.layout.CornerRadii;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;

import static app.tessilla.i18n.Texts.tr;

/** A short example of terminal text with the colors of a scheme. */
final class SchemePreview extends VBox {

    private static final int RED = 1;
    private static final int GREEN = 2;
    private static final int YELLOW = 3;
    private static final int BLUE = 4;
    private static final int MAGENTA = 5;
    private static final int CYAN = 6;
    private static final int BRIGHT_BLACK = 8;
    private static final double DOT = 5;

    SchemePreview() {
        getStyleClass().add("scheme-preview");
    }

    void show(TerminalColors scheme) {
        setBackground(fill(scheme.background(), 4));
        var plain = scheme.foreground();
        var cursor = text(" ", plain, false);
        cursor.setBackground(fill(scheme.cursor(), 0));
        var selected = text(tr("schemePreview.documents"), scheme.background(), true);
        selected.setBackground(fill(color(scheme, GREEN), 0));
        getChildren().setAll(
                new HBox(text("anna@server", color(scheme, GREEN), true), text(":", plain, false),
                        text(tr("schemePreview.projects"), color(scheme, BLUE), true),
                        text("$ ls -l ", plain, false), cursor),
                new HBox(text("drwxr-xr-x anna  ", plain, false),
                        text(tr("schemePreview.sources"), color(scheme, BLUE), true),
                        text("  ", plain, false), selected),
                new HBox(text("-rwxr-xr-x anna  ", plain, false),
                        text(tr("schemePreview.script"), color(scheme, GREEN), true),
                        text("  " + tr("schemePreview.photo"), color(scheme, MAGENTA), false),
                        text("  link", color(scheme, CYAN), false)),
                new HBox(text(tr("schemePreview.error") + " ", color(scheme, RED), true),
                        text(tr("schemePreview.missing") + " ", plain, false),
                        text(tr("schemePreview.warning") + " ", color(scheme, YELLOW), false),
                        text(tr("schemePreview.comment"), color(scheme, BRIGHT_BLACK), false)));
    }

    /** The basic colors: the normal ones above, the bright ones below. */
    static GridPane dots(TerminalColors scheme) {
        var dots = new GridPane(3, 3);
        for (int i = 0; i < TerminalColors.COLORS; i++) {
            var dot = new Circle(DOT, Color.web(color(scheme, i)));
            dot.getStyleClass().add("scheme-dot");
            dots.add(dot, i % 8, i / 8);
        }
        return dots;
    }

    private static String color(TerminalColors scheme, int index) {
        return scheme.colors().get(index);
    }

    private static Label text(String text, String color, boolean bold) {
        var label = new Label(text);
        label.getStyleClass().add("scheme-text");
        // Inline, because the colors come from the scheme and not from the style sheets.
        label.setStyle("-fx-text-fill: " + color + ";" + (bold ? " -fx-font-weight: bold;" : ""));
        label.setMinWidth(USE_PREF_SIZE);
        return label;
    }

    private static Background fill(String color, double radius) {
        return new Background(new BackgroundFill(Color.web(color), new CornerRadii(radius), Insets.EMPTY));
    }
}
