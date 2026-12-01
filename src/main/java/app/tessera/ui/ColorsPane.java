package app.tessera.ui;

import app.tessera.settings.ColorSettings;
import app.tessera.settings.TerminalColors;
import app.tessera.terminal.ColorSchemes;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Chooses and edits the color schemes of the terminals, one for each theme. Unlike the other
 * preferences, a choice is saved and applied at once, so that the user can see it.
 */
public final class ColorsPane extends BorderPane {

    private static final Logger LOG = LoggerFactory.getLogger(ColorsPane.class);

    /** Saves and applies the colors. */
    @FunctionalInterface
    public interface SaveAction {
        void save(ColorSettings colors) throws IOException;
    }

    private final SaveAction onSave;
    private final Predicate<String> confirmation;

    private final CheckBox generate = new CheckBox("Genera la palette di 256 colori dai 16 di base");
    private final CheckBox harmonious = new CheckBox("Palette armoniosa: non invertire i colori degli schemi chiari");
    private final ToggleButton dark = new ToggleButton("Tema scuro");
    private final ToggleButton light = new ToggleButton("Tema chiaro");
    private final Label currentName = new Label();
    private final SchemePreview currentPreview = new SchemePreview();
    private final TextField search = new TextField();
    private final ListView<TerminalColors> list = new ListView<>();
    private final Label error = new Label();
    private final VBox listPage;

    private ColorSettings colors;

    /**
     * @param darkTheme    whether to start with the scheme of the dark theme
     * @param confirmation asks before deleting, and returns whether to go on
     */
    public ColorsPane(ColorSettings current, boolean darkTheme, SaveAction onSave, Predicate<String> confirmation) {
        colors = current;
        this.onSave = onSave;
        this.confirmation = confirmation;
        generate.setId("palette-generate");
        generate.setOnAction(_ -> savePalette());
        harmonious.setId("palette-harmonious");
        harmonious.setOnAction(_ -> savePalette());
        harmonious.disableProperty().bind(generate.selectedProperty().not());

        var modes = new ToggleGroup();
        modes.getToggles().addAll(dark, light);
        modes.selectToggle(darkTheme ? dark : light);
        // One mode is always selected.
        modes.selectedToggleProperty().subscribe((before, now) -> {
            if (now == null) {
                before.setSelected(true);
            } else {
                refresh();
            }
        });
        dark.setId("mode-dark");
        light.setId("mode-light");
        currentName.setId("current-scheme");
        currentName.getStyleClass().add("scheme-name");
        var edit = button("Modifica…", "edit-scheme", () -> edit(current()));
        var header = new HBox(8, new Label("Schema attuale:"), currentName, spacer(), edit);
        header.setAlignment(Pos.CENTER_LEFT);

        search.setId("scheme-search");
        search.setPromptText("Cerca uno schema");
        search.textProperty().subscribe((_, _) -> refresh());
        list.setId("scheme-list");
        list.setCellFactory(_ -> new Cell());
        list.setPlaceholder(new Label("Nessuno schema corrisponde alla ricerca"));
        // Only moving in the list must not change the terminals.
        list.setOnKeyPressed(event -> {
            var selected = list.getSelectionModel().getSelectedItem();
            if (selected != null && (event.getCode() == KeyCode.ENTER || event.getCode() == KeyCode.SPACE)) {
                event.consume();
                choose(selected);
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);
        listPage = new VBox(8, generate, harmonious, new HBox(light, dark), header, currentPreview, search, list);

        error.setId("colors-error");
        error.getStyleClass().add("form-error");
        error.setWrapText(true);
        error.setMinHeight(USE_PREF_SIZE);
        error.managedProperty().bind(error.textProperty().isNotEmpty());
        getStyleClass().addAll("hosts-pane", "colors-pane");
        getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
        setBottom(error);
        show(current);
    }

    /** Shows other colors, saved by something else. Closes the editor, which could bring back the old ones. */
    public void show(ColorSettings saved) {
        colors = saved;
        generate.setSelected(saved.generate());
        harmonious.setSelected(saved.harmonious());
        error.setText("");
        setCenter(listPage);
        refresh();
    }

    /** Whether a scheme is being edited, and is not saved yet. */
    public boolean isEditing() {
        return getCenter() != listPage;
    }

    private boolean isDark() {
        return dark.isSelected();
    }

    private TerminalColors current() {
        var chosen = colors.scheme(isDark());
        return chosen == null ? ColorSchemes.tessera(isDark()) : chosen;
    }

    private void refresh() {
        var current = current();
        currentName.setText(current.name());
        currentPreview.show(current);
        var words = search.getText().toLowerCase(Locale.ROOT).strip();
        var shown = Stream.of(
                        Stream.of(ColorSchemes.tessera(isDark())), colors.custom().stream(),
                        ColorSchemes.community().stream())
                .flatMap(schemes -> schemes)
                .filter(scheme -> scheme.name().toLowerCase(Locale.ROOT).contains(words))
                .toList();
        if (list.getItems().equals(shown)) {
            // Keeps the position in the list.
            list.refresh();
        } else {
            list.getItems().setAll(shown);
        }
        list.getSelectionModel().select(current);
    }

    private void choose(TerminalColors scheme) {
        // The scheme of Tessera is not copied: a new version can improve it.
        save(colors.withScheme(isDark(), scheme.equals(ColorSchemes.tessera(isDark())) ? null : scheme));
    }

    private void savePalette() {
        save(colors.withPalette(generate.isSelected(), harmonious.isSelected()));
    }

    /** Returns whether it succeeded. Otherwise the previous colors are shown again. */
    private boolean save(ColorSettings changed) {
        error.setText("");
        try {
            onSave.save(changed);
            colors = changed;
            refresh();
            return true;
        } catch (IOException e) {
            LOG.warn("Could not save the colors", e);
            generate.setSelected(colors.generate());
            harmonious.setSelected(colors.harmonious());
            error.setText("Salvataggio non riuscito: " + e.getMessage());
            return false;
        }
    }

    // --- Custom schemes ---

    private boolean isCustom(TerminalColors scheme) {
        return colors.custom().contains(scheme);
    }

    private static boolean isReserved(String name) {
        return Stream.concat(Stream.of(ColorSchemes.TESSERA_LIGHT, ColorSchemes.TESSERA_DARK),
                ColorSchemes.community().stream()).anyMatch(scheme -> scheme.hasName(name));
    }

    private void edit(TerminalColors scheme) {
        error.setText("");
        // Only a scheme of the user can be replaced: changing another one makes a copy.
        var replaced = isCustom(scheme) ? scheme : null;
        var editor = new SchemeEditor(scheme, replaced == null ? unusedName(scheme.name()) : scheme.name());
        var title = new Label(replaced == null ? "Nuovo schema" : "Modifica schema");
        title.getStyleClass().add("page-title");
        var save = button("Salva", "save-scheme", () -> {
            try {
                saveEdited(editor.toColors(), replaced);
            } catch (IllegalArgumentException e) {
                error.setText(e.getMessage());
            }
        });
        save.setDefaultButton(true);
        var cancel = button("Annulla", "cancel-scheme", () -> show(colors));
        cancel.setCancelButton(true);
        VBox.setVgrow(editor, Priority.ALWAYS);
        setCenter(new VBox(12, title, editor, new HBox(8, spacer(), cancel, save)));
        editor.focusFirst();
    }

    private void saveEdited(TerminalColors edited, TerminalColors replaced) {
        if (isReserved(edited.name())) {
            throw new IllegalArgumentException("Questo nome è già usato da uno schema di Tessera: scegline un altro");
        }
        var custom = new ArrayList<>(colors.custom());
        custom.remove(replaced);
        if (custom.stream().anyMatch(scheme -> scheme.hasName(edited.name()))) {
            throw new IllegalArgumentException("Hai già uno schema con questo nome");
        }
        custom.add(edited);
        custom.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
        var changed = colors.withCustom(custom);
        // The other theme can use the same scheme.
        for (boolean mode : List.of(true, false)) {
            if (mode == isDark() || replaced != null && replaced.equals(colors.scheme(mode))) {
                changed = changed.withScheme(mode, edited);
            }
        }
        if (save(changed)) {
            show(colors);
        }
    }

    /** The themes that use the scheme keep it, until the user chooses another one. */
    private void delete(TerminalColors scheme) {
        if (confirmation.test("Eliminare lo schema \"" + scheme.name() + "\"? Se è in uso, i terminali lo "
                + "mantengono finché non ne scegli un altro.")) {
            save(colors.withCustom(colors.custom().stream().filter(other -> !other.equals(scheme)).toList()));
        }
    }

    private String unusedName(String name) {
        // Leaves space for the rest of the name.
        var base = name.substring(0, Math.min(name.length(), TerminalColors.MAX_NAME - 20)).strip();
        var candidate = base + " (modificato)";
        for (int i = 2; isUsed(candidate); i++) {
            candidate = base + " (modificato " + i + ")";
        }
        return candidate;
    }

    private boolean isUsed(String name) {
        return isReserved(name) || colors.custom().stream().anyMatch(scheme -> scheme.hasName(name));
    }

    private static Button button(String text, String id, Runnable action) {
        var button = new Button(text);
        button.setId(id);
        button.setMinWidth(USE_PREF_SIZE);
        button.setOnAction(_ -> action.run());
        return button;
    }

    private static Region spacer() {
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    private final class Cell extends ListCell<TerminalColors> {

        private final Label name = new Label();
        private final Node chosen = Icons.icon(FontAwesomeSolid.CHECK, "scheme-chosen");
        private final Button delete = Icons.button(FontAwesomeSolid.TRASH, "", "Elimina schema",
                () -> delete(getItem()));
        private final HBox dots = new HBox();
        private final SchemePreview preview = new SchemePreview();
        private final VBox content;

        private Cell() {
            name.getStyleClass().add("scheme-name");
            chosen.managedProperty().bind(chosen.visibleProperty());
            delete.managedProperty().bind(delete.visibleProperty());
            delete.getStyleClass().add("delete-scheme");
            var header = new HBox(8, chosen, name, spacer(), delete, dots);
            header.setAlignment(Pos.CENTER_LEFT);
            content = new VBox(6, header, preview);
            // Long previews must not make the list scroll sideways.
            setPrefWidth(0);
            preview.setMinWidth(0);
            setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && event.isStillSincePress() && getItem() != null) {
                    choose(getItem());
                }
            });
        }

        @Override
        protected void updateItem(TerminalColors scheme, boolean empty) {
            super.updateItem(scheme, empty);
            if (empty || scheme == null) {
                setGraphic(null);
                setAccessibleText(null);
                return;
            }
            name.setText(scheme.name());
            chosen.setVisible(scheme.equals(current()));
            delete.setVisible(isCustom(scheme));
            dots.getChildren().setAll(SchemePreview.dots(scheme));
            preview.show(scheme);
            setAccessibleText(scheme.name() + (chosen.isVisible() ? ", in uso" : ""));
            setGraphic(content);
        }
    }
}
