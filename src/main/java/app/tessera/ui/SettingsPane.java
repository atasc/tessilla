package app.tessera.ui;

import app.tessera.i18n.Language;
import app.tessera.settings.ColorSettings;
import app.tessera.settings.Command;
import app.tessera.settings.Settings;
import app.tessera.settings.Shortcut;
import app.tessera.settings.Theme;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static app.tessera.i18n.Texts.tr;

/** Form for the preferences. The rules are in {@link Settings} and {@link Shortcut}. */
public final class SettingsPane extends BorderPane {

    private static final Logger LOG = LoggerFactory.getLogger(SettingsPane.class);

    /** Saves and applies the preferences. */
    @FunctionalInterface
    public interface SaveAction {
        void save(Settings settings) throws IOException;
    }

    /** The first choice of the font. */
    private final String automatic = tr("settingsPane.automatic");
    private final ComboBox<Language> language = new ComboBox<>();
    private final ComboBox<Theme> theme = new ComboBox<>();
    private final ComboBox<String> font = new ComboBox<>();
    private final TextField fontSize = new TextField();
    private final TextField lockMinutes = new TextField();
    private final TextField transfers = new TextField();
    private final CheckBox restoreLayout = new CheckBox(tr("settingsPane.restore"));
    private final CheckBox confirmClose = new CheckBox(tr("settingsPane.confirmClose"));
    private final Map<Command, TextField> shortcutFields = new EnumMap<>(Command.class);
    private final Map<Command, Shortcut> shortcuts = new EnumMap<>(Command.class);
    private final Label error = new Label();
    /** What the form shows if nothing has been changed. */
    private Settings shown;

    /**
     * @param fonts   fixed-width fonts to choose from
     * @param onSave  saves and applies the preferences; if it fails, the form stays open
     * @param onClose closes the form
     */
    public SettingsPane(Settings current, List<String> fonts, SaveAction onSave, Runnable onClose) {
        choices(language, Language.values(), Language::label);
        choices(theme, Theme.values(), Theme::label);
        font.getItems().add(automatic);
        font.getItems().addAll(fonts);
        font.setMaxWidth(Double.MAX_VALUE);

        var general = form();
        row(general, tr("settingsPane.language"), language);
        row(general, tr("settingsPane.theme"), theme);
        row(general, tr("settingsPane.font"), font);
        row(general, tr("settingsPane.fontSize"), fontSize);
        row(general, tr("settingsPane.lock"), lockMinutes);
        row(general, tr("settingsPane.transfers", Settings.MIN_TRANSFERS, Settings.MAX_TRANSFERS),
                transfers);
        row(general, "", restoreLayout);
        row(general, "", confirmClose);

        var keys = form();
        for (var command : Command.values()) {
            var field = shortcutField(command);
            shortcutFields.put(command, field);
            row(keys, command.label(), field);
        }
        var help = new Label(tr("settingsPane.help"));
        help.setWrapText(true);
        help.setMinHeight(Region.USE_PREF_SIZE);

        var content = new VBox(12, title(tr("settingsPane.general")), general,
                title(tr("settingsPane.shortcuts")), help, keys);
        content.getStyleClass().add("settings-content");
        var scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);

        error.setId("settings-error");
        error.getStyleClass().add("form-error");
        error.setWrapText(true);
        error.setMinHeight(USE_PREF_SIZE);
        error.managedProperty().bind(error.textProperty().isNotEmpty());
        var version = new Label("Tessera " + AppVersion.current());
        version.setId("app-version");
        version.getStyleClass().add("app-version");
        version.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        HBox.setHgrow(version, Priority.ALWAYS);
        var save = button(tr("common.save"), "save-settings", () -> {
            if (save(onSave)) {
                onClose.run();
            }
        });
        var buttons = new HBox(8, button(tr("settingsPane.defaults"), "default-settings", () -> show(Settings.DEFAULT)),
                version, button(tr("common.cancel"), "cancel-settings", onClose), save);
        buttons.getStyleClass().add("settings-buttons");

        getStyleClass().add("hosts-pane");
        getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
        setCenter(scroll);
        setBottom(new VBox(error, buttons));

        language.setId("settings-language");
        theme.setId("settings-theme");
        font.setId("settings-font");
        fontSize.setId("settings-font-size");
        lockMinutes.setId("settings-lock");
        transfers.setId("settings-transfers");
        restoreLayout.setId("settings-restore");
        confirmClose.setId("settings-confirm-close");
        load(current);
    }

    /** Shows preferences saved by something else. */
    public void load(Settings saved) {
        show(saved);
        // The colors are not in this form, so they must not look like a change.
        shown = saved.withColors(ColorSettings.DEFAULT);
    }

    /** Whether the form has changes that are not saved. */
    public boolean isEditing() {
        try {
            return !read().equals(shown);
        } catch (IllegalArgumentException e) {
            // Some text is not valid yet.
            return true;
        }
    }

    /** Shows other preferences, without saving them. */
    private void show(Settings settings) {
        error.setText("");
        language.setValue(settings.language());
        theme.setValue(settings.theme());
        if (!settings.fontFamily().isEmpty() && !font.getItems().contains(settings.fontFamily())) {
            // Keep the saved choice, even if the font is not installed now.
            font.getItems().add(settings.fontFamily());
        }
        font.setValue(settings.fontFamily().isEmpty() ? automatic : settings.fontFamily());
        fontSize.setText(Integer.toString(settings.fontSize()));
        lockMinutes.setText(Integer.toString(settings.lockMinutes()));
        transfers.setText(Integer.toString(settings.transfers()));
        restoreLayout.setSelected(settings.restoreLayout());
        confirmClose.setSelected(settings.confirmClose());
        shortcuts.clear();
        shortcuts.putAll(settings.shortcuts());
        shortcutFields.keySet().forEach(this::showShortcut);
    }

    private void showShortcut(Command command) {
        var shortcut = shortcuts.get(command);
        shortcutFields.get(command).setText(shortcut == null ? "" : shortcut.label());
    }

    private TextField shortcutField(Command command) {
        var field = new TextField();
        field.setId("shortcut-" + command.name());
        field.setEditable(false);
        field.setPromptText(tr("settingsPane.none"));
        field.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            var key = event.getCode();
            boolean plain = !event.isControlDown() && !event.isAltDown() && !event.isMetaDown();
            if (key.isModifierKey() || plain && (key == KeyCode.TAB || key == KeyCode.ESCAPE)) {
                // Still useful to move between the fields.
                return;
            }
            event.consume();
            error.setText("");
            if (plain && (key == KeyCode.BACK_SPACE || key == KeyCode.DELETE)) {
                shortcuts.remove(command);
            } else {
                try {
                    shortcuts.put(command, Shortcut.of(event));
                } catch (IllegalArgumentException e) {
                    error.setText(e.getMessage());
                }
            }
            showShortcut(command);
        });
        return field;
    }

    private boolean save(SaveAction action) {
        error.setText("");
        try {
            var edited = read();
            action.save(edited);
            shown = edited;
            return true;
        } catch (IllegalArgumentException e) {
            error.setText(e.getMessage());
        } catch (IOException e) {
            LOG.warn("Could not save the settings", e);
            error.setText(tr("settingsPane.notSaved", e.getMessage()));
        }
        return false;
    }

    private Settings read() {
        return new Settings(
                font.getValue().equals(automatic) ? "" : font.getValue(),
                number(fontSize, tr("settingsPane.fontSizeField")),
                number(lockMinutes, tr("settingsPane.lockField")),
                restoreLayout.isSelected(), theme.getValue(), shortcuts)
                .withTransfers(number(transfers, tr("settingsPane.transfersField")))
                .withLanguage(language.getValue())
                .withConfirmClose(confirmClose.isSelected());
    }

    private static int number(TextField field, String name) {
        try {
            return Integer.parseInt(field.getText().strip());
        } catch (NumberFormatException _) {
            throw new IllegalArgumentException(tr("settingsPane.notInteger", name));
        }
    }

    private static <T> void choices(ComboBox<T> box, T[] values, Function<T, String> label) {
        box.getItems().addAll(values);
        box.setConverter(new StringConverter<>() {
            @Override
            public String toString(T choice) {
                return choice == null ? "" : label.apply(choice);
            }

            @Override
            public T fromString(String text) {
                throw new UnsupportedOperationException("The list is not editable");
            }
        });
        box.setMaxWidth(Double.MAX_VALUE);
    }

    private static GridPane form() {
        var form = new GridPane();
        form.getStyleClass().add("form");
        var labels = new ColumnConstraints();
        labels.setMinWidth(USE_PREF_SIZE);
        var fields = new ColumnConstraints();
        fields.setHgrow(Priority.ALWAYS);
        form.getColumnConstraints().addAll(labels, fields);
        return form;
    }

    private static void row(GridPane form, String text, Node field) {
        var label = new Label(text);
        label.setMinWidth(USE_PREF_SIZE);
        label.setLabelFor(field);
        form.addRow(form.getRowCount(), label, field);
    }

    private static Label title(String text) {
        var title = new Label(text);
        title.getStyleClass().add("page-title");
        return title;
    }

    private static Button button(String text, String id, Runnable action) {
        var button = new Button(text);
        button.setId(id);
        button.setMinWidth(USE_PREF_SIZE);
        button.setOnAction(_ -> action.run());
        return button;
    }
}
