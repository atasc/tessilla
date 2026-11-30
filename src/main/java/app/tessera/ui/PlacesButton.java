package app.tessera.ui;

import app.tessera.files.RemoteFile;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;

import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Menu of the favorite folders of one side. */
final class PlacesButton extends MenuButton {

    /** Where the favorites are stored. */
    interface Store {

        List<String> load() throws IOException;

        void set(String folder, boolean favorite) throws IOException;
    }

    private final Store store;
    private final Supplier<String> current;
    private final Consumer<String> onOpen;
    private final Consumer<String> onProblem;

    /** @param current folder that is open, or an empty string */
    PlacesButton(String id, Store store, Supplier<String> current, Consumer<String> onOpen,
                 Consumer<String> onProblem) {
        super("★");
        this.store = store;
        this.current = current;
        this.onOpen = onOpen;
        this.onProblem = onProblem;
        setId(id);
        setMinWidth(USE_PREF_SIZE);
        setAccessibleText("Cartelle preferite");
        // The menu opens only if it is not empty.
        getItems().setAll(new MenuItem());
        setOnShowing(_ -> refresh());
    }

    void refresh() {
        getItems().clear();
        try {
            var folders = store.load();
            var here = current.get();
            boolean favorite = folders.contains(here);
            var toggle = item(favorite ? "Togli questa cartella dai preferiti" : "Aggiungi questa cartella ai preferiti",
                    () -> change(here, !favorite));
            toggle.setDisable(here.isEmpty());
            getItems().add(toggle);
            if (!folders.isEmpty()) {
                getItems().add(new SeparatorMenuItem());
            }
            folders.forEach(folder -> getItems().add(item(RemoteFile.visible(folder), () -> onOpen.accept(folder))));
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
