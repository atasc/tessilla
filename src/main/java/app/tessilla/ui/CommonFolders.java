package app.tessilla.ui;

import app.tessilla.files.FilesException;
import app.tessilla.files.LocalFiles;
import app.tessilla.storage.UserFolders;
import javafx.css.PseudoClass;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import static app.tessilla.i18n.Texts.tr;

/**
 * The folders that everyone has on a computer, one click away beside the list of the files.
 */
final class CommonFolders extends ScrollPane {

  /**
   * @param id last part of the identifier of its button
   */
  record Place(String id, String name, FontAwesomeSolid icon, Path folder) {
  }

  private static final PseudoClass CURRENT = PseudoClass.getPseudoClass("current");

  private final VBox buttons = new VBox();
  private final Consumer<Path> onOpen;
  private Path current;
  private boolean named = true;

  CommonFolders(Consumer<Path> onOpen) {
    this.onOpen = onOpen;
    setId("local-common");
    setContent(buttons);
    setFitToWidth(true);
    setHbarPolicy(ScrollBarPolicy.NEVER);
    setMinWidth(USE_PREF_SIZE);
    setMinHeight(0);
    getStyleClass().add("common-folders");
  }

  /**
   * Looks for the folders that exist. It reads the disk: not on the JavaFX thread.
   */
  static List<Place> find(Map<String, String> environment, Path home) {
    var places = new ArrayList<Place>();
    add(places, "home", tr("commonFolders.home"), FontAwesomeSolid.HOME, home);
    for (var kind : UserFolders.Kind.values()) {
      UserFolders.find(kind, environment, home).ifPresent(folder ->
          add(places, kind.name().toLowerCase(Locale.ROOT), name(kind), icon(kind), folder));
    }
    return places;
  }

  private static void add(List<Place> places, String id, String name, FontAwesomeSolid icon, Path folder) {
    try {
      // The open folder never has links in its path: without them the two can be compared.
      places.add(new Place(id, name, icon, LocalFiles.resolve(folder)));
    } catch (FilesException _) {
      // It cannot be opened either.
    }
  }

  private static String name(UserFolders.Kind kind) {
    return switch (kind) {
      case DESKTOP -> tr("commonFolders.desktop");
      case DOCUMENTS -> tr("commonFolders.documents");
      case DOWNLOAD -> tr("commonFolders.downloads");
      case PICTURES -> tr("commonFolders.pictures");
      case MUSIC -> tr("commonFolders.music");
      case VIDEOS -> tr("commonFolders.videos");
    };
  }

  private static FontAwesomeSolid icon(UserFolders.Kind kind) {
    return switch (kind) {
      case DESKTOP -> FontAwesomeSolid.DESKTOP;
      case DOCUMENTS -> FontAwesomeSolid.FILE_ALT;
      case DOWNLOAD -> FontAwesomeSolid.DOWNLOAD;
      case PICTURES -> FontAwesomeSolid.IMAGE;
      case MUSIC -> FontAwesomeSolid.MUSIC;
      case VIDEOS -> FontAwesomeSolid.FILM;
    };
  }

  void show(List<Place> places) {
    buttons.getChildren().setAll(places.stream().map(this::button).toList());
    update();
  }

  /**
   * Marks the folder that is open, if it is one of these.
   */
  void setCurrent(Path folder) {
    current = folder;
    update();
  }

  /**
   * @param named whether there is room for the names, and not only for the icons
   */
  void setNamed(boolean named) {
    if (this.named != named) {
      this.named = named;
      update();
    }
  }

  private Button button(Place place) {
    var button = Icons.button(place.icon(), "local-common-" + place.id(), place.name(),
        () -> onOpen.accept(place.folder()));
    button.setText(place.name());
    button.setMnemonicParsing(false);
    button.setTooltip(new Tooltip(place.folder().toString()));
    button.setMaxWidth(Double.MAX_VALUE);
    button.setUserData(place);
    return button;
  }

  private void update() {
    for (var node : buttons.getChildren()) {
      var button = (Button) node;
      button.setContentDisplay(named ? ContentDisplay.LEFT : ContentDisplay.GRAPHIC_ONLY);
      button.pseudoClassStateChanged(CURRENT, ((Place) button.getUserData()).folder().equals(current));
    }
  }
}
