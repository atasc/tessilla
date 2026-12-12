package app.tessilla.ui;

import app.tessilla.settings.ColorSettings;
import app.tessilla.settings.Theme;
import app.tessilla.terminal.ColorSchemes;
import app.tessilla.testing.Fx;
import javafx.scene.Scene;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ThemesTest {

  private static final ColorSettings ROSE_PINE_MOON = ColorSettings.DEFAULT.withScheme(false,
      ColorSchemes.community().stream().filter(scheme -> scheme.name().equals("Rose Pine Moon"))
          .findFirst().orElseThrow());

  @BeforeAll
  static void startToolkit() throws Exception {
    Fx.start();
  }

  @Test
  void menusUseTheTerminalColorsOnlyWhenTheyStandOut() {
    var light = css(ROSE_PINE_MOON, false);
    assertTrue(light.contains("-fx-background-color: #232136;"), light);
    assertTrue(light.contains("-fx-text-fill: #e0def4;"), light);
    // The schemes of Tessilla are almost the color of the menus: the usual highlight stays.
    for (var standard : List.of(css(ROSE_PINE_MOON, true), css(ColorSettings.DEFAULT, false))) {
      assertFalse(standard.contains("menu-item"), standard);
    }
    assertTrue(Themes.contrast(Color.web("#232136"), Color.WHITE) > Themes.MIN_CONTRAST);
    assertEquals(1, Themes.contrast(Color.BLACK, Color.BLACK), 1e-9);
  }

  @Test
  void theHighlightedItemChangesWithTheSchemeInOpenWindows() throws Exception {
    var themes = new Themes();
    var owner = new StackPane(new Label("terminale"));
    var menu = new ContextMenu(new MenuItem("Dividi a destra"), new MenuItem("Dividi in basso"));
    var stage = Fx.call(() -> {
      themes.set(Theme.LIGHT);
      var window = new Stage();
      window.setTitle("Tessilla UI test");
      window.setScene(themes.install(new Scene(owner, 300, 200)));
      window.show();
      menu.show(owner, window.getX() + 10, window.getY() + 10);
      return window;
    });
    try {
      var before = awaitHighlight(menu);
      Fx.call(() -> {
        themes.setColors(ROSE_PINE_MOON);
        // Installing again does not add the sheet twice.
        themes.install(stage.getScene());
        return null;
      });
      assertEquals(1, Fx.call(() -> stage.getScene().getStylesheets().stream()
          .filter(sheet -> sheet.startsWith("data:")).count()));
      assertEquals(List.of(themes.menuStyles()), Fx.call(() -> stage.getScene().getStylesheets().stream()
          .filter(sheet -> sheet.startsWith("data:")).toList()));
      // Menus take the style sheets of their window when they open.
      Fx.call(() -> {
        menu.hide();
        menu.show(owner, stage.getX() + 10, stage.getY() + 10);
        return null;
      });
      assertEquals(Color.web("#232136"), awaitHighlight(menu));
      assertFalse(before.equals(Color.web("#232136")), before.toString());
      Fx.save(Fx.snapshot(menu.getScene().getRoot()), "menu-terminal-colors");

      // The dark theme uses the scheme of the dark theme, here the one of Tessilla.
      Fx.call(() -> {
        themes.set(Theme.DARK);
        return null;
      });
      assertEquals(List.of(Themes.menuStyles(ROSE_PINE_MOON, true)), Fx.call(() -> stage.getScene()
          .getStylesheets().stream().filter(sheet -> sheet.startsWith("data:")).toList()));
    } finally {
      Fx.call(() -> {
        menu.hide();
        stage.close();
        return null;
      });
    }
  }

  @Test
  void theFrameTakesTheColorsOfTheChosenScheme() throws Exception {
    var themes = new Themes();
    var bar = new StackPane();
    bar.getStyleClass().add("tab-bar");
    var root = new StackPane(bar);
    root.getStylesheets().add(WorkspaceView.class.getResource("workspace.css").toExternalForm());
    var stage = Fx.call(() -> {
      themes.set(Theme.LIGHT);
      var window = new Stage();
      window.setTitle("Tessilla UI test");
      window.setScene(themes.install(new Scene(root, 300, 200)));
      window.show();
      return window;
    });
    try {
      // Without a chosen scheme, the colors of theme.css, in both themes.
      assertEquals(Color.web("#d9dee6"), background(bar));
      Fx.call(() -> {
        themes.set(Theme.DARK);
        return null;
      });
      assertEquals(Color.web("#0e1116"), background(bar));

      Fx.call(() -> {
        themes.set(Theme.LIGHT);
        themes.setColors(ROSE_PINE_MOON);
        return null;
      });
      var expected = Color.web("#232136").interpolate(Color.BLACK, 0.35);
      assertEquals(expected.getRed(), background(bar).getRed(), 0.01);
      assertEquals(expected.getBlue(), background(bar).getBlue(), 0.01);
    } finally {
      Fx.call(() -> {
        stage.close();
        return null;
      });
    }
  }

  @Test
  void theFrameKeepsItsColorsWhenTheTextWouldBeHardToRead() {
    var scheme = ROSE_PINE_MOON.scheme(false);
    var frame = Themes.frameStyles(scheme);
    assertTrue(frame.contains("-tessilla-frame-text-strong: #e0def4;"), frame);
    // What stands beside the terminals takes all the colors from the same scheme.
    assertTrue(frame.contains("." + Themes.FRAME + " {"), frame);
    assertTrue(frame.contains("-tessilla-text: #e0def4;"), frame);
    assertTrue(frame.contains("-tessilla-surface: #232136;"), frame);
    assertTrue(frame.contains("-fx-control-inner-background:"), frame);
    var unreadable = new app.tessilla.settings.TerminalColors("Grigio", "#777777", "#707070", "#777777",
        scheme.colors());
    assertFalse(Themes.frameStyles(unreadable).contains("-tessilla-frame"), Themes.frameStyles(unreadable));
    // A cursor like the background does not mark the active pane: the text does.
    var hidden = new app.tessilla.settings.TerminalColors("Nascosto", "#e0def4", "#232136", "#2a273f",
        scheme.colors());
    assertTrue(Themes.frameStyles(hidden).contains("-tessilla-frame-accent: #e0def4;"));
    assertFalse(css(ColorSettings.DEFAULT, true).contains("-tessilla-frame"));
  }

  private static Color background(Region region) throws Exception {
    return Fx.call(() -> {
      region.getScene().getRoot().applyCss();
      return (Color) region.getBackground().getFills().getLast().getFill();
    });
  }

  /**
   * The background of the first item, highlighted, once the menu has its style.
   */
  private static Color awaitHighlight(ContextMenu menu) throws Exception {
    var found = new java.util.concurrent.atomic.AtomicReference<Color>();
    assertTrue(Fx.waitUntil(() -> {
      try {
        found.set(Fx.call(() -> {
          var item = (Region) menu.getItems().getFirst().getStyleableNode();
          item.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("focused"), true);
          menu.getScene().getRoot().applyCss();
          var background = item.getBackground();
          return background == null ? null : (Color) background.getFills().getLast().getFill();
        }));
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
      return found.get() != null;
    }, 15_000), "the menu has no style");
    return found.get();
  }

  private static String css(ColorSettings colors, boolean dark) {
    var url = Themes.menuStyles(colors, dark);
    return new String(Base64.getDecoder().decode(url.substring(url.indexOf(',') + 1)), StandardCharsets.UTF_8);
  }

  /**
   * A tooltip opens just below and to the right of the pointer. A shadow makes its window larger
   * than what it shows, up to under the pointer: the window behind then sees the pointer leave,
   * and JavaFX closes the tooltip a moment after it opened. Its window must begin where it shows.
   */
  @Test
  void theWindowOfATooltipDoesNotReachThePointer() throws Exception {
    var themes = new Themes();
    var tooltip = Fx.call(() -> new Tooltip("Connessioni - Ctrl+Shift+H"));
    var stage = Fx.call(() -> {
      var window = new Stage();
      window.setTitle("Tessilla UI test");
      window.setScene(themes.install(new Scene(new StackPane(new Label("terminale")), 300, 200)));
      window.setX(100);
      window.setY(100);
      window.show();
      tooltip.show(window, 200, 150);
      return window;
    });
    try {
      assertEquals(200, Fx.call(tooltip::getX), 0.5);
      assertEquals(150, Fx.call(tooltip::getY), 0.5);
    } finally {
      Fx.run(() -> {
        tooltip.hide();
        stage.close();
      });
    }
  }

  /**
   * A tooltip takes its font from the node it belongs to. The question mark of the help is an
   * icon, whose font is Font Awesome, which draws letters as icons of capitals: the help must
   * keep the font of the interface.
   */
  @Test
  void theHelpOfAQuestionMarkKeepsTheFontOfTheInterface() throws Exception {
    var themes = new Themes();
    var help = Fx.call(() -> Forms.help("Solo con SCP: la shell che esegue i comandi sui file."));
    var tooltip = Fx.call(() -> (Tooltip) help.getProperties().values().stream()
        .filter(Tooltip.class::isInstance).findFirst().orElseThrow());
    var stage = Fx.call(() -> {
      var window = new Stage();
      window.setTitle("Tessilla UI test");
      window.setScene(themes.install(new Scene(new StackPane(help), 300, 200)));
      window.show();
      tooltip.show(help, 200, 150);
      tooltip.getScene().getRoot().applyCss();
      return window;
    });
    try {
      var fonts = Fx.call(() -> tooltip.getScene().getRoot().lookupAll(".text").stream()
          .map(text -> ((javafx.scene.text.Text) text).getFont().getFamily()).distinct().toList());
      assertEquals(List.of("System"), fonts);
    } finally {
      Fx.run(() -> {
        tooltip.hide();
        stage.close();
      });
    }
  }

}
