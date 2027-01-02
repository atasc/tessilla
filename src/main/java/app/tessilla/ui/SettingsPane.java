package app.tessilla.ui;

import app.tessilla.i18n.Language;
import app.tessilla.settings.*;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.*;
import javafx.util.StringConverter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Function;

import static app.tessilla.i18n.Texts.tr;
import static app.tessilla.ui.Forms.*;

/**
 * Form for the preferences. The rules are in {@link Settings} and {@link Shortcut}.
 */
public final class SettingsPane extends BorderPane {

  private static final Logger LOG = LoggerFactory.getLogger(SettingsPane.class);

  /**
   * Saves and applies the preferences.
   */
  @FunctionalInterface
  public interface SaveAction {
    void save(Settings settings) throws IOException;
  }

  /**
   * The first choice of the font.
   */
  private final String automatic = tr("settingsPane.automatic");
  private final ComboBox<Language> language = new ComboBox<>();
  private final ComboBox<Theme> theme = new ComboBox<>();
  private final ComboBox<String> font = new ComboBox<>();
  private final TextField fontSize = new TextField();
  private final TextField lockMinutes = new TextField();
  private final TextField transfers = new TextField();
  private final CheckBox restoreLayout = new CheckBox(tr("settingsPane.restore"));
  private final CheckBox confirmClose = new CheckBox(tr("settingsPane.confirmClose"));
  private final CheckBox checkUpdates = new CheckBox(tr("settingsPane.checkUpdates"));
  private final CheckBox desktopNotices = new CheckBox(tr("settingsPane.desktopNotices"));
  private final CheckBox nativeWindow = new CheckBox(tr("settingsPane.nativeWindow"));
  private final Map<Command, TextField> shortcutFields = new TreeMap<>();
  private final Map<Command, Shortcut> shortcuts = new TreeMap<>();
  private final Label error = new Label();
  /**
   * What the form shows if nothing has been changed.
   */
  private Settings shown;
  /**
   * Receives the web addresses to open.
   */
  private Consumer<String> browser = WebLinks::browse;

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
    row(general, "", checkUpdates);
    if (DesktopNotices.available()) {
      row(general, "", desktopNotices);
    }
    var nativeWindowNote = new Label(tr("settingsPane.nativeWindowNote"));
    nativeWindowNote.getStyleClass().add("settings-note");
    nativeWindowNote.setWrapText(true);
    row(general, "", new VBox(2, nativeWindow, nativeWindowNote));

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
    Messages.message(error, Messages.Kind.ERROR);
    var version = new Label("Tessilla " + AppVersion.current());
    version.setId("app-version");
    var website = new Hyperlink(WebLinks.WEBSITE.substring("https://".length()));
    website.setId("app-website");
    website.setOnAction(_ -> {
      website.setVisited(false);
      browser.accept(WebLinks.WEBSITE);
    });
    var about = new HBox(4, version, website);
    about.getStyleClass().add("app-version");
    about.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
    HBox.setHgrow(about, Priority.ALWAYS);
    var save = button(tr("common.save"), "save-settings", () -> {
      if (save(onSave)) {
        onClose.run();
      }
    });
    var buttons = new HBox(8, button(tr("settingsPane.defaults"), "default-settings", () -> show(Settings.defaults())),
        about, button(tr("common.cancel"), "cancel-settings", onClose), save);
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
    checkUpdates.setId("settings-check-updates");
    desktopNotices.setId("settings-desktop-notices");
    nativeWindow.setId("settings-native-window");
    load(current);
  }

  /**
   * Changes how web addresses are opened. For the tests.
   */
  void setBrowser(Consumer<String> action) {
    browser = action;
  }

  /**
   * Shows preferences saved by something else.
   */
  public void load(Settings saved) {
    show(saved);
    // The colors and the editors are not in this form, so they must not look like a change.
    shown = saved.withColors(ColorSettings.DEFAULT).withEditors(EditorSettings.DEFAULT);
  }

  /**
   * Whether the form has changes that are not saved.
   */
  public boolean isEditing() {
    try {
      return !read().equals(shown);
    } catch (IllegalArgumentException e) {
      // Some text is not valid yet.
      return true;
    }
  }

  /**
   * Shows other preferences, without saving them.
   */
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
    checkUpdates.setSelected(settings.checkUpdates());
    desktopNotices.setSelected(settings.desktopNotices());
    nativeWindow.setSelected(settings.nativeWindow());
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
    // The names of the commands of plugins have dots, which an id cannot have.
    field.setId("shortcut-" + command.name().replace('.', '_'));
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
        .withConfirmClose(confirmClose.isSelected())
        .withCheckUpdates(checkUpdates.isSelected())
        .withDesktopNotices(desktopNotices.isSelected())
        .withNativeWindow(nativeWindow.isSelected());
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
}
