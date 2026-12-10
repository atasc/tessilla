package app.tessilla.ui;

import app.tessilla.settings.TerminalColors;
import app.tessilla.terminal.ColorSchemes;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.stream.Stream;

import static app.tessilla.i18n.Texts.tr;

/** Chooses the color scheme of one host. Nothing is saved here: the choice is part of the form. */
final class HostColors extends VBox {

    private final List<TerminalColors> schemes;
    private final Label name = new Label();
    private final Button clear = new Button(tr("hostColors.useGeneral"));
    private final SchemePreview preview = new SchemePreview();
    private final SchemeList list = new SchemeList(this::choose, _ -> { });
    private TerminalColors chosen;

    /**
     * @param current scheme of the host, or null for the one in the settings
     * @param custom  schemes made by the user
     */
    HostColors(TerminalColors current, List<TerminalColors> custom) {
        super(8);
        schemes = Stream.of(Stream.of(ColorSchemes.TESSILLA_DARK, ColorSchemes.TESSILLA_LIGHT), custom.stream(),
                ColorSchemes.community().stream()).flatMap(part -> part).toList();
        name.setId("host-scheme");
        name.getStyleClass().add("scheme-name");
        clear.setId("host-scheme-clear");
        clear.setMinWidth(USE_PREF_SIZE);
        clear.setOnAction(_ -> choose(null));
        preview.managedProperty().bind(preview.visibleProperty());
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var header = new HBox(8, new Label(tr("hostColors.scheme")), name, spacer, clear);
        header.setAlignment(Pos.CENTER_LEFT);
        VBox.setVgrow(list, Priority.ALWAYS);
        getStyleClass().add("colors-pane");
        getChildren().addAll(header, preview, list);
        choose(current);
        list.scrollToChosen();
    }

    /** The chosen scheme, or null for the one in the settings. */
    TerminalColors chosen() {
        return chosen;
    }

    private void choose(TerminalColors scheme) {
        chosen = scheme;
        name.setText(scheme == null ? tr("hostColors.general") : scheme.name());
        clear.setDisable(scheme == null);
        preview.setVisible(scheme != null);
        if (scheme != null) {
            preview.show(scheme);
        }
        list.show(schemes, scheme, List.of());
    }
}
