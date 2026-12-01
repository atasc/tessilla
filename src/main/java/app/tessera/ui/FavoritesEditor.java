package app.tessera.ui;

import app.tessera.files.Places.Favorites;
import app.tessera.files.RemoteFile;
import javafx.collections.ListChangeListener;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;

import static app.tessera.i18n.Texts.tr;

/**
 * Adds, changes, deletes and sorts the favorite folders of one side. It works on a copy: nothing
 * is saved here.
 */
final class FavoritesEditor extends VBox {

    private final boolean local;
    private final TextField path = new TextField();
    private final Label problem = new Label();
    private final Side own;
    /** Null for the folders of this computer, which are the same for every host. */
    private final Side shared;
    private final TabPane tabs = new TabPane();
    private Runnable onOpen = () -> { };
    private Runnable onSelection = () -> { };

    /**
     * @param local whether the folders are on this computer
     * @param here  folder that is open, or an empty string
     */
    FavoritesEditor(Favorites start, boolean local, String here) {
        super(8);
        this.local = local;
        path.setId("favorite-path");
        path.setText(here);
        path.setPromptText(tr("favoritesEditor.prompt"));
        // With this action, Enter does not press the button that saves and closes the window.
        path.setOnAction(_ -> shown().add());
        var label = new Label(tr("favoritesEditor.folder"));
        label.setLabelFor(path);
        problem.setId("favorite-problem");
        problem.setWrapText(true);
        problem.setMinHeight(USE_PREF_SIZE);
        problem.setStyle("-fx-text-fill: -tessera-error-text;");
        problem.managedProperty().bind(problem.textProperty().isNotEmpty());
        own = new Side("own", start.own());
        getChildren().addAll(label, path);
        if (local) {
            shared = null;
            VBox.setVgrow(own, Priority.ALWAYS);
            getChildren().add(own);
        } else {
            shared = new Side("shared", start.shared());
            own.moveTo(shared, tr("favoritesEditor.toShared"), tr("favoritesEditor.toSharedHelp"));
            shared.moveTo(own, tr("favoritesEditor.toOwn"), tr("favoritesEditor.toOwnHelp"));
            tabs.getTabs().addAll(new Tab(tr("favoritesEditor.own"), own),
                    new Tab(tr("favoritesEditor.shared"), shared));
            tabs.getTabs().getLast().setTooltip(new Tooltip(tr("favoritesEditor.sharedHelp")));
            tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
            tabs.getSelectionModel().selectedItemProperty().subscribe((_, _) -> {
                problem.setText("");
                onSelection.run();
            });
            VBox.setVgrow(tabs, Priority.ALWAYS);
            getChildren().add(tabs);
        }
        getChildren().add(problem);
        setPrefSize(620, 420);
    }

    Favorites toFavorites() {
        return new Favorites(own.folders(), shared == null ? List.of() : shared.folders());
    }

    /** The selected folder, if there is only one. */
    Optional<String> selected() {
        var selected = shown().list.getSelectionModel().getSelectedItems();
        return selected.size() == 1 ? Optional.ofNullable(selected.getFirst()) : Optional.empty();
    }

    /** Sets what a double click on a folder does. */
    void setOnOpen(Runnable action) {
        onOpen = action;
    }

    /** Sets what to call after {@link #selected} may have changed. */
    void setOnSelection(Runnable action) {
        onSelection = action;
    }

    void showProblem(String text) {
        problem.setText(text);
    }

    void focusFirst() {
        path.requestFocus();
        path.selectAll();
    }

    private Side shown() {
        return shared != null && tabs.getSelectionModel().getSelectedIndex() == 1 ? shared : own;
    }

    /** The folder that was typed. Two ways to write the same one must not become two favorites. */
    private String typed() {
        var text = path.getText().strip();
        if (local && (text.equals("~") || text.startsWith("~/"))) {
            text = System.getProperty("user.home") + text.substring(1);
        }
        if (!text.startsWith("/")) {
            throw new IllegalArgumentException(tr("favoritesEditor.notAbsolute"));
        }
        while (text.length() > 1 && text.endsWith("/")) {
            text = text.substring(0, text.length() - 1);
        }
        return text;
    }

    /** One list, with its buttons. */
    private final class Side extends HBox {

        private final ListView<String> list = new ListView<>();
        private final VBox buttons = new VBox(6);
        private final Button change;
        private final Button delete;
        private final Button up;
        private final Button down;
        private final Button sort;
        /** Null if there is no other list. */
        private Button move;

        private Side(String id, List<String> folders) {
            super(8);
            list.setId("favorites-" + id);
            list.getItems().setAll(folders);
            list.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
            list.setPlaceholder(new Label(tr("favoritesEditor.empty")));
            list.setCellFactory(_ -> new ListCell<>() {
                {
                    setOnMouseClicked(event -> {
                        if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2
                                && event.isStillSincePress() && !event.isShortcutDown() && !event.isShiftDown()
                                && getItem() != null && selected().isPresent()) {
                            onOpen.run();
                        }
                    });
                }

                @Override
                protected void updateItem(String folder, boolean empty) {
                    super.updateItem(folder, empty);
                    setText(empty || folder == null ? null : RemoteFile.visible(folder));
                }
            });
            list.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
                if (event.getCode() == KeyCode.DELETE) {
                    delete();
                } else if (event.isAltDown() && event.getCode() == KeyCode.UP) {
                    move(-1);
                } else if (event.isAltDown() && event.getCode() == KeyCode.DOWN) {
                    move(1);
                } else {
                    return;
                }
                event.consume();
            });
            HBox.setHgrow(list, Priority.ALWAYS);

            change = button(tr("common.edit"), id + "-change", tr("favoritesEditor.changeHelp"), this::change);
            delete = button(tr("common.delete"), id + "-delete", tr("favoritesEditor.deleteHelp"), this::delete);
            up = button(tr("favoritesEditor.up"), id + "-up", tr("favoritesEditor.upHelp"), () -> move(-1));
            down = button(tr("favoritesEditor.down"), id + "-down", tr("favoritesEditor.downHelp"),
                    () -> move(1));
            sort = button(tr("favoritesEditor.sort"), id + "-sort", tr("favoritesEditor.sortHelp"), this::sort);
            buttons.getChildren().addAll(
                    button(tr("favoritesEditor.add"), id + "-add", tr("favoritesEditor.addHelp"), this::add),
                    change, delete, up, down, sort);
            buttons.setMinWidth(USE_PREF_SIZE);
            buttons.setFillWidth(true);
            getChildren().addAll(list, buttons);
            setStyle("-fx-padding: 8 0 0 0;");

            list.getSelectionModel().getSelectedItems().addListener((ListChangeListener<String>) _ -> {
                if (shown() == this) {
                    selected().ifPresent(path::setText);
                }
                update();
            });
            // The parts of a selection change one after the other: the buttons must follow the last one.
            list.getSelectionModel().getSelectedIndices().addListener((ListChangeListener<Integer>) _ -> update());
            list.getSelectionModel().selectedItemProperty().subscribe((_, _) -> update());
            path.textProperty().subscribe((_, _) -> update());
            update();
        }

        /** Adds a button that moves the selected folders to another list. */
        private void moveTo(Side other, String text, String explanation) {
            move = button(text, (this == own ? "own" : "shared") + "-move", explanation, () -> {
                var chosen = List.copyOf(list.getSelectionModel().getSelectedItems());
                remove();
                var folders = new ArrayList<>(other.folders());
                chosen.stream().filter(folder -> !folders.contains(folder)).forEach(folders::add);
                other.list.getItems().setAll(folders);
                other.update();
            });
            buttons.getChildren().add(move);
            update();
        }

        private List<String> folders() {
            return List.copyOf(list.getItems());
        }

        private void update() {
            var chosen = new TreeSet<>(list.getSelectionModel().getSelectedIndices());
            int size = list.getItems().size();
            change.setDisable(chosen.size() != 1
                    || path.getText().strip().equals(list.getSelectionModel().getSelectedItem()));
            delete.setDisable(chosen.isEmpty());
            // Selected folders that are already at the end of the list cannot move.
            up.setDisable(chosen.isEmpty() || chosen.last() == chosen.size() - 1);
            down.setDisable(chosen.isEmpty() || chosen.first() == size - chosen.size());
            sort.setDisable(size < 2);
            if (move != null) {
                move.setDisable(chosen.isEmpty());
            }
            onSelection.run();
        }

        private void add() {
            attempt(() -> {
                var folder = typed();
                checkNew(folder);
                list.getItems().add(folder);
                select(List.of(list.getItems().size() - 1));
            });
        }

        private void change() {
            int index = list.getSelectionModel().getSelectedIndex();
            attempt(() -> {
                var folder = typed();
                if (!folder.equals(list.getItems().get(index))) {
                    checkNew(folder);
                    list.getItems().set(index, folder);
                }
                select(List.of(index));
            });
        }

        private void checkNew(String folder) {
            if (list.getItems().contains(folder)) {
                throw new IllegalArgumentException(tr("favoritesEditor.repeated"));
            }
        }

        private void delete() {
            problem.setText("");
            remove();
        }

        /** Then selects the folder that took the place of the first one, to go on from there. */
        private void remove() {
            var chosen = new TreeSet<>(list.getSelectionModel().getSelectedIndices());
            if (chosen.isEmpty()) {
                return;
            }
            var folders = new ArrayList<>(list.getItems());
            chosen.descendingSet().forEach(index -> folders.remove((int) index));
            list.getItems().setAll(folders);
            select(folders.isEmpty() ? List.of() : List.of(Math.min(chosen.first(), folders.size() - 1)));
        }

        /** Moves the selected folders by one place. Those that cannot move stay together. */
        private void move(int step) {
            problem.setText("");
            var chosen = new TreeSet<>(list.getSelectionModel().getSelectedIndices());
            var folders = new ArrayList<>(list.getItems());
            var moved = new ArrayList<Integer>();
            for (int index : step < 0 ? chosen : chosen.descendingSet()) {
                int target = index + step;
                if (target < 0 || target >= folders.size() || moved.contains(target)) {
                    moved.add(index);
                } else {
                    Collections.swap(folders, index, target);
                    moved.add(target);
                }
            }
            list.getItems().setAll(folders);
            select(moved);
        }

        private void sort() {
            problem.setText("");
            var chosen = List.copyOf(list.getSelectionModel().getSelectedItems());
            var folders = new ArrayList<>(list.getItems());
            folders.sort(String.CASE_INSENSITIVE_ORDER.thenComparing(String::compareTo));
            list.getItems().setAll(folders);
            select(chosen.stream().map(folders::indexOf).toList());
        }

        private void select(List<Integer> indexes) {
            list.getSelectionModel().clearSelection();
            indexes.forEach(list.getSelectionModel()::select);
            if (!indexes.isEmpty()) {
                list.scrollTo(Collections.min(indexes));
            }
            update();
        }

        private void attempt(Runnable action) {
            problem.setText("");
            try {
                action.run();
            } catch (IllegalArgumentException e) {
                problem.setText(e.getMessage());
            }
        }

        private static Button button(String text, String id, String explanation, Runnable action) {
            var button = new Button(text);
            button.setId("favorites-" + id);
            button.setMaxWidth(Double.MAX_VALUE);
            button.setMinWidth(USE_PREF_SIZE);
            button.setTooltip(new Tooltip(explanation));
            button.setOnAction(_ -> action.run());
            return button;
        }
    }
}
