package app.tessilla.ui;

import app.tessilla.files.RemoteFile;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static app.tessilla.i18n.Texts.tr;

/** Moves among folders, local or remote. Paths are absolute and use {@code /}. */
final class FolderBar extends HBox {

    private static final double INDENT = 12;
    private static final String ROOT = "/";

    private final StringProperty folder = new SimpleStringProperty("");
    private final MenuButton current = new MenuButton();
    private final FolderHistory history = new FolderHistory();
    private final Consumer<String> onOpen;

    /**
     * @param side   start of the identifiers of the buttons
     * @param onOpen opens a folder
     * @param onHome opens the home folder
     */
    FolderBar(String side, PlacesButton places, Consumer<String> onOpen, Runnable onUp, Runnable onHome,
              Runnable onRefresh) {
        this.onOpen = onOpen;
        current.setId(side + "-folder");
        current.setGraphic(Icons.icon(FontAwesomeSolid.FOLDER, "folder-icon"));
        current.setMnemonicParsing(false);
        current.setMinWidth(70);
        current.setMaxWidth(200);
        current.setAccessibleText(tr("folderBar.current"));
        current.setTooltip(new Tooltip(tr("folderBar.goUp")));
        current.textProperty().bind(folder.map(path -> RemoteFile.visible(nameOf(path))));
        current.disableProperty().bind(folder.isEmpty());
        folder.subscribe(path -> current.getItems().setAll(chain(path).stream()
                .map(target -> item(target, target.equals(path), onOpen)).toList()));

        var back = Icons.button(FontAwesomeSolid.ARROW_LEFT, side + "-back", tr("folderBar.back"), this::back);
        var forward = Icons.button(FontAwesomeSolid.ARROW_RIGHT, side + "-forward", tr("folderBar.forward"),
                this::forward);
        back.disableProperty().bind(history.canGoBackProperty().not());
        forward.disableProperty().bind(history.canGoForwardProperty().not());
        var up = Icons.button(FontAwesomeSolid.LEVEL_UP_ALT, side + "-up", tr("folderBar.up"), onUp);
        var root = Icons.button(FontAwesomeSolid.HDD, side + "-root", tr("folderBar.root"),
                () -> onOpen.accept(ROOT));
        var atTop = folder.isEmpty().or(folder.isEqualTo(ROOT));
        up.disableProperty().bind(atTop);
        root.disableProperty().bind(folder.isEqualTo(ROOT));
        var space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(4);
        getStyleClass().add("folder-bar");
        getChildren().addAll(current, places, space, back, forward, up, root,
                Icons.button(FontAwesomeSolid.HOME, side + "-home", tr("folderBar.home"), onHome),
                Icons.button(FontAwesomeSolid.SYNC_ALT, side + "-refresh", tr("folderBar.refresh"), onRefresh));
    }

    /** Shows the open folder, or nothing if the path is empty. */
    void show(String path) {
        folder.set(path);
        history.opened(path);
    }

    /** Opens the folder that was open before the current one, if there is one. */
    void back() {
        history.back().ifPresent(onOpen);
    }

    /** Opens again the folder left by going back, if there is one. */
    void forward() {
        history.forward().ifPresent(onOpen);
    }

    /** Whether there is a folder above the given one. */
    static boolean hasParent(String path) {
        return !path.isEmpty() && !path.equals(ROOT);
    }

    /** The folders from the root to the given one, which comes last. */
    static List<String> chain(String path) {
        if (path.isEmpty()) {
            return List.of();
        }
        var folders = new ArrayList<String>();
        folders.add(ROOT);
        for (int slash = path.indexOf('/', 1); slash >= 0; slash = path.indexOf('/', slash + 1)) {
            folders.add(path.substring(0, slash));
        }
        if (hasParent(path)) {
            folders.add(path);
        }
        return folders;
    }

    private static String nameOf(String path) {
        return hasParent(path) ? path.substring(path.lastIndexOf('/') + 1) : path;
    }

    private static MenuItem item(String target, boolean open, Consumer<String> onOpen) {
        var icon = new HBox(Icons.icon(target.equals(ROOT) ? FontAwesomeSolid.HDD
                : open ? FontAwesomeSolid.FOLDER_OPEN : FontAwesomeSolid.FOLDER, "folder-icon"));
        icon.setPadding(new Insets(0, 0, 0, INDENT * (chain(target).size() - 1)));
        var item = new MenuItem(RemoteFile.visible(nameOf(target)), icon);
        item.setMnemonicParsing(false);
        item.setDisable(open);
        item.setOnAction(_ -> onOpen.accept(target));
        return item;
    }
}
