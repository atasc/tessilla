package app.tessilla.ui;

import app.tessilla.files.Places.Favorites;
import app.tessilla.files.RemoteFile;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Tooltip;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static app.tessilla.i18n.Texts.tr;

/** Menu to choose a folder of one side, also among the favorite ones. */
final class PlacesButton extends MenuButton {

    /** Where the favorites are stored. */
    interface Store {

        Favorites load() throws IOException;

        void set(String folder, boolean favorite) throws IOException;

        /** Replaces all of them, or fails if they are not {@code before} any more. */
        void replace(Favorites before, Favorites after) throws IOException;
    }

    private final Store store;
    private final FileDialogs dialogs;
    private final boolean local;
    private final Supplier<String> current;
    private final Consumer<String> onOpen;
    private final Runnable onType;
    private final Consumer<String> onProblem;

    /**
     * @param local   whether the folders are on this computer
     * @param current folder that is open, or an empty string
     * @param onType  lets the user type a folder
     */
    PlacesButton(String id, Store store, FileDialogs dialogs, boolean local, Supplier<String> current, Consumer<String> onOpen,
                 Runnable onType, Consumer<String> onProblem) {
        super("", Icons.icon(FontAwesomeSolid.FOLDER_OPEN, "folder-icon"));
        this.onType = onType;
        this.store = store;
        this.dialogs = dialogs;
        this.local = local;
        this.current = current;
        this.onOpen = onOpen;
        this.onProblem = onProblem;
        setId(id);
        setMinWidth(USE_PREF_SIZE);
        setAccessibleText(tr("placesButton.open"));
        setTooltip(new Tooltip(tr("placesButton.open")));
        // The menu opens only if it is not empty.
        getItems().setAll(new MenuItem());
        setOnShowing(_ -> refresh());
    }

    void refresh() {
        getItems().setAll(item(tr("placesButton.type"), onType), new SeparatorMenuItem());
        try {
            var folders = store.load();
            var here = current.get();
            boolean favorite = folders.own().contains(here);
            var toggle = item(favorite ? tr("placesButton.remove") : tr("placesButton.add"),
                    () -> change(here, !favorite));
            toggle.setGraphic(Icons.icon(FontAwesomeSolid.STAR, favorite ? "favorite-icon" : "file-icon"));
            toggle.setDisable(here.isEmpty());
            getItems().addAll(toggle, item(tr("placesButton.manage"), this::manage));
            addFolders(folders.own(), FontAwesomeSolid.FOLDER);
            addFolders(folders.shared().stream().filter(folder -> !folders.own().contains(folder)).toList(),
                    FontAwesomeSolid.SHARE_ALT);
        } catch (IOException e) {
            getItems().add(item(tr("placesButton.unavailable"), () -> onProblem.accept(e.getMessage())));
        }
    }

    private void addFolders(List<String> folders, FontAwesomeSolid icon) {
        if (!folders.isEmpty()) {
            getItems().add(new SeparatorMenuItem());
        }
        for (var folder : folders) {
            var place = item(RemoteFile.visible(folder), () -> onOpen.accept(folder));
            place.setGraphic(Icons.icon(icon, "folder-icon"));
            getItems().add(place);
        }
    }

    private void manage() {
        try {
            var before = store.load();
            dialogs.editFavorites(before, local, current.get(), after -> {
                if (!after.equals(before)) {
                    store.replace(before, after);
                }
            }).ifPresent(onOpen);
        } catch (IOException e) {
            onProblem.accept(e.getMessage());
        }
    }

    private void change(String folder, boolean favorite) {
        try {
            store.set(folder, favorite);
        } catch (IOException e) {
            onProblem.accept(tr("placesButton.notSaved", e.getMessage()));
        }
    }

    private static MenuItem item(String text, Runnable action) {
        var item = new MenuItem(text);
        item.setMnemonicParsing(false);
        item.setOnAction(_ -> action.run());
        return item;
    }
}
