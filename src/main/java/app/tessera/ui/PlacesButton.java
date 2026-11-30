package app.tessera.ui;

import app.tessera.files.RemoteFile;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Tooltip;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Menu to choose a folder of one side, also among the favorite ones. */
final class PlacesButton extends MenuButton {

    /** Where the favorites are stored. */
    interface Store {

        List<String> load() throws IOException;

        void set(String folder, boolean favorite) throws IOException;
    }

    private final Store store;
    private final Supplier<String> current;
    private final Consumer<String> onOpen;
    private final Runnable onType;
    private final Consumer<String> onProblem;

    /**
     * @param current folder that is open, or an empty string
     * @param onType  lets the user type a folder
     */
    PlacesButton(String id, Store store, Supplier<String> current, Consumer<String> onOpen,
                 Runnable onType, Consumer<String> onProblem) {
        super("", Icons.icon(FontAwesomeSolid.FOLDER_OPEN, "folder-icon"));
        this.onType = onType;
        this.store = store;
        this.current = current;
        this.onOpen = onOpen;
        this.onProblem = onProblem;
        setId(id);
        setMinWidth(USE_PREF_SIZE);
        setAccessibleText("Apri una cartella o una delle preferite");
        setTooltip(new Tooltip("Apri una cartella o una delle preferite"));
        // The menu opens only if it is not empty.
        getItems().setAll(new MenuItem());
        setOnShowing(_ -> refresh());
    }

    void refresh() {
        getItems().setAll(item("Vai a una cartella…", onType), new SeparatorMenuItem());
        try {
            var folders = store.load();
            var here = current.get();
            boolean favorite = folders.contains(here);
            var toggle = item(favorite ? "Togli questa cartella dai preferiti" : "Aggiungi questa cartella ai preferiti",
                    () -> change(here, !favorite));
            toggle.setGraphic(Icons.icon(FontAwesomeSolid.STAR, favorite ? "favorite-icon" : "file-icon"));
            toggle.setDisable(here.isEmpty());
            getItems().add(toggle);
            if (!folders.isEmpty()) {
                getItems().add(new SeparatorMenuItem());
            }
            for (var folder : folders) {
                var place = item(RemoteFile.visible(folder), () -> onOpen.accept(folder));
                place.setGraphic(Icons.icon(FontAwesomeSolid.FOLDER, "folder-icon"));
                getItems().add(place);
            }
        } catch (IOException e) {
            getItems().add(item("Preferiti non disponibili", () -> onProblem.accept(e.getMessage())));
        }
    }

    private void change(String folder, boolean favorite) {
        try {
            store.set(folder, favorite);
        } catch (IOException e) {
            onProblem.accept("Preferiti non salvati: " + e.getMessage());
        }
    }

    private static MenuItem item(String text, Runnable action) {
        var item = new MenuItem(text);
        item.setMnemonicParsing(false);
        item.setOnAction(_ -> action.run());
        return item;
    }
}
