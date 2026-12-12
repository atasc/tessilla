package app.tessilla.ui;

import app.tessilla.settings.ColorSettings;
import app.tessilla.settings.Settings;
import app.tessilla.settings.TerminalColors;
import app.tessilla.settings.Theme;
import app.tessilla.terminal.ColorSchemes;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.WeakChangeListener;
import javafx.scene.Scene;
import javafx.scene.paint.Color;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Applies the chosen theme to every window, also while it is open. Dialogs need it too: they get the
 * style sheets of their owner, but not its color scheme. Use on the JavaFX thread only.
 *
 * <p>The highlighted item of the menus has the colors of the terminals, when they stand out enough
 * from the menu. When the user chooses a terminal scheme, the frame around the terminals, the bar of
 * the tabs and the headers of the panes, takes its colors too. So does every node with the style
 * class {@value #FRAME}, such as the conversation of the assistant beside the terminals: inside it,
 * all the colors of theme.css, also those of the controls, come from the scheme.
 */
public final class Themes {

  private static final String STYLES = Themes.class.getResource("theme.css").toExternalForm();
  /**
   * Keeps the listener of a scene as long as the scene.
   */
  private static final String MENU_LISTENER = "tessilla.menuStyles";
  /**
   * The style class of what stands beside the terminals and takes the colors of their frame.
   */
  public static final String FRAME = "tessilla-frame";
  /**
   * Background of the menus, from theme.css.
   */
  private static final Color LIGHT_MENU = Color.WHITE;
  private static final Color DARK_MENU = Color.web("#1b212b");
  /**
   * Below this, the highlighted item would be hard to tell from the others.
   */
  static final double MIN_CONTRAST = 1.6;
  /**
   * The least contrast of the names of the tabs, as WCAG asks for large text.
   */
  static final double MIN_TEXT_CONTRAST = 3;

  private final ObjectProperty<Theme> theme = new SimpleObjectProperty<>(Theme.SYSTEM);
  private final ObjectProperty<ColorSettings> colors = new SimpleObjectProperty<>(Settings.DEFAULT.colors());
  /**
   * Null until the first window, because the theme of the system is known only on the JavaFX thread.
   */
  private final StringProperty menuStyles = new SimpleStringProperty();

  public Theme get() {
    return theme.get();
  }

  public void set(Theme chosen) {
    theme.set(chosen);
  }

  /**
   * Uses the colors of the terminals for the highlighted item of the menus.
   */
  public void setColors(ColorSettings chosen) {
    colors.set(chosen);
  }

  /**
   * Whether the windows show the dark theme.
   */
  private boolean isDark() {
    return theme.get() == Theme.DARK
        || theme.get() == Theme.SYSTEM && Platform.getPreferences().getColorScheme() == ColorScheme.DARK;
  }

  /**
   * The style sheet with the colors of the menus.
   */
  String menuStyles() {
    return menuStyles.get();
  }

  public Scene install(Scene scene) {
    if (menuStyles.get() == null) {
      Runnable update = () -> menuStyles.set(menuStyles(colors.get(), isDark()));
      theme.subscribe(update);
      colors.subscribe(update);
      Platform.getPreferences().colorSchemeProperty().subscribe(update);
      update.run();
    }
    var sheets = scene.getStylesheets();
    if (!sheets.contains(STYLES)) {
      sheets.add(STYLES);
    }
    if (!scene.getProperties().containsKey(MENU_LISTENER)) {
      sheets.add(menuStyles.get());
      ChangeListener<String> update = (_, before, now) -> {
        int index = sheets.indexOf(before);
        if (index >= 0) {
          sheets.set(index, now);
        } else {
          sheets.add(now);
        }
      };
      // The scene keeps its listener; a closed window does not stay in memory because of it.
      scene.getProperties().put(MENU_LISTENER, update);
      menuStyles.addListener(new WeakChangeListener<>(update));
    }
    scene.getPreferences().colorSchemeProperty().bind(theme.map(Themes::colorScheme));
    return scene;
  }

  /**
   * Without a value, JavaFX follows the system, even when it changes.
   */
  private static ColorScheme colorScheme(Theme theme) {
    return switch (theme) {
      case SYSTEM -> null;
      case LIGHT -> ColorScheme.LIGHT;
      case DARK -> ColorScheme.DARK;
    };
  }

  /**
   * The colors of the highlighted item in the theme that is shown. A media query cannot choose them:
   * in the windows of the menus, JavaFX does not apply it according to the theme.
   */
  static String menuStyles(ColorSettings colors, boolean dark) {
    var terminal = colors.scheme(dark) == null ? ColorSchemes.tessilla(dark) : colors.scheme(dark);
    var frame = colors.scheme(dark) == null ? "" : frameStyles(terminal);
    boolean standsOut = contrast(Color.web(terminal.background()), dark ? DARK_MENU : LIGHT_MENU) >= MIN_CONTRAST;
    var css = standsOut ? """
        .context-menu .menu-item:focused {
            -fx-background: %1$s;
            -fx-background-color: %1$s;
        }
        .context-menu .menu-item:focused > .label {
            -fx-text-fill: %2$s;
        }
        .context-menu .menu-item:focused > .right-container > .arrow,
        .context-menu .check-menu-item:focused:checked > .left-container > .check,
        .context-menu .radio-menu-item:focused:checked > .left-container > .radio {
            -fx-background-color: %2$s;
        }
        """.formatted(terminal.background(), terminal.foreground())
        : "/* The colors of the terminal would not stand out: the menus keep the usual ones. */\n";
    css += frame;
    return "data:text/css;base64," + Base64.getEncoder().encodeToString(css.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * The colors of the frame from a terminal scheme: its background, a little lighter or darker for
   * each level, its text, and its cursor as the accent. Empty if the text would be hard to read.
   * The scheme of Tessilla gives the colors of theme.css, so these follow the same steps.
   */
  static String frameStyles(TerminalColors scheme) {
    var background = Color.web(scheme.background());
    var text = Color.web(scheme.foreground());
    boolean dark = luminance(background) < luminance(text);
    Color window;
    Color header;
    Color raised;
    Color selected;
    Color hover;
    if (dark) {
      window = background.interpolate(Color.BLACK, 0.35);
      header = background.interpolate(text, 0.05);
      raised = background.interpolate(text, 0.09);
      selected = background.interpolate(text, 0.14);
      hover = background.interpolate(text, 0.22);
    } else {
      window = background.interpolate(text, 0.12);
      header = background.interpolate(text, 0.06);
      raised = background.interpolate(text, 0.03);
      selected = background;
      hover = background.interpolate(text, 0.2);
    }
    if (!readable(text, window, hover)) {
      return "/* The text of the terminal would be hard to read: the frame keeps the usual colors. */\n";
    }
    // The names of the tabs that are not selected are fainter, as long as they stay readable.
    var muted = text.interpolate(background, 0.3);
    if (!readable(muted, window, hover)) {
      muted = text.interpolate(background, 0.15);
    }
    if (!readable(muted, window, hover)) {
      muted = text;
    }
    var cursor = Color.web(scheme.cursor());
    // The accent marks the active pane: if the cursor is too close to the frame, the text marks it.
    var accent = contrast(cursor, raised) >= MIN_CONTRAST && contrast(cursor, window) >= MIN_CONTRAST ? cursor : text;
    return """
        .root {
            -tessilla-frame-window: %s;
            -tessilla-frame-header: %s;
            -tessilla-frame-raised: %s;
            -tessilla-frame-selected: %s;
            -tessilla-frame-hover: %s;
            -tessilla-frame-text-muted: %s;
            -tessilla-frame-text-strong: %s;
            -tessilla-frame-accent: %s;
        }
        """.formatted(web(window), web(header), web(raised), web(selected), web(hover), web(muted), web(text),
        web(accent)) + frameNodeStyles(scheme, dark, window, header, raised, selected, hover, muted, text, accent);
  }

  /**
   * All the colors of theme.css for the nodes of the frame: those of the frame, and the others
   * from the same scheme. The cards of the outcomes take the blue, yellow, red and green of the
   * terminal, faint for the background and full for the text, when it can be read.
   */
  private static String frameNodeStyles(TerminalColors scheme, boolean dark, Color window, Color header,
                                        Color raised, Color selected, Color hover, Color muted, Color text,
                                        Color accent) {
    var background = Color.web(scheme.background());
    var surface = dark ? background : selected;
    var border = background.interpolate(text, dark ? 0.32 : 0.42);
    var blue = Color.web(scheme.colors().get(dark ? 12 : 4));
    var css = new StringBuilder("." + FRAME + " {\n");
    var values = new java.util.LinkedHashMap<String, Color>();
    values.put("-tessilla-window", window);
    values.put("-tessilla-surface", surface);
    values.put("-tessilla-header", header);
    values.put("-tessilla-raised", raised);
    values.put("-tessilla-selected", selected);
    values.put("-tessilla-hover", hover);
    values.put("-tessilla-selection", background.interpolate(blue, 0.35));
    values.put("-tessilla-border", border);
    values.put("-tessilla-text-muted", muted);
    values.put("-tessilla-text", text);
    values.put("-tessilla-text-strong", text);
    // The accent of the frame marks the active pane; here it colors text, which must be read.
    var yellow = Color.web(scheme.colors().get(dark ? 11 : 3));
    values.put("-tessilla-accent", readable(accent, surface, raised) ? accent
        : readable(yellow, surface, raised) ? yellow : text);
    String[][] outcomes = {{"info", "4"}, {"warning", "3"}, {"error", "1"}, {"success", "2"}};
    for (var outcome : outcomes) {
      int index = Integer.parseInt(outcome[1]);
      var color = Color.web(scheme.colors().get(dark ? index + 8 : index));
      var fill = surface.interpolate(color, dark ? 0.14 : 0.1);
      var strong = readable(color, fill) ? color : text;
      values.put("-tessilla-" + outcome[0] + "-fill", fill);
      values.put("-tessilla-" + outcome[0] + "-line", surface.interpolate(color, 0.5));
      values.put("-tessilla-" + outcome[0] + "-strong", strong);
    }
    values.put("-tessilla-error-text", values.get("-tessilla-error-strong"));
    values.put("-tessilla-success-text", values.get("-tessilla-success-strong"));
    values.put("-tessilla-problem", values.get("-tessilla-error-strong"));
    // The controls of JavaFX take their colors from these, as in theme.css.
    values.put("-fx-base", selected);
    values.put("-fx-background", raised);
    values.put("-fx-control-inner-background", dark ? header : selected);
    values.put("-fx-control-inner-background-alt", dark ? header.interpolate(raised, 0.5) : raised);
    values.put(dark ? "-fx-light-text-color" : "-fx-dark-text-color", text);
    values.put("-fx-box-border", border);
    values.put("-fx-text-box-border", border);
    values.put("-fx-selection-bar-non-focused", background.interpolate(blue, 0.35));
    values.put("-fx-cell-hover-color", selected);
    values.forEach((name, color) -> css.append("    ").append(name).append(": ").append(web(color)).append(";\n"));
    if (dark) {
      // By default borders are darker than the control, and would disappear.
      css.append("    -fx-outer-border: derive(-fx-color, 35%);\n");
    }
    return css.append("}\n").toString();
  }

  private static boolean readable(Color text, Color... backgrounds) {
    for (var background : backgrounds) {
      if (contrast(text, background) < MIN_TEXT_CONTRAST) {
        return false;
      }
    }
    return true;
  }

  private static String web(Color color) {
    return String.format("#%02x%02x%02x", Math.round(color.getRed() * 255), Math.round(color.getGreen() * 255),
        Math.round(color.getBlue() * 255));
  }

  /**
   * Contrast ratio of two colors, from 1 to 21, as in WCAG.
   */
  static double contrast(Color first, Color second) {
    double a = luminance(first);
    double b = luminance(second);
    return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
  }

  private static double luminance(Color color) {
    return 0.2126 * linear(color.getRed()) + 0.7152 * linear(color.getGreen()) + 0.0722 * linear(color.getBlue());
  }

  private static double linear(double channel) {
    return channel <= 0.03928 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
  }
}
