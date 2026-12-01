package app.tessera.ui;

import app.tessera.profile.CollapsedGroups;
import app.tessera.profile.HostProfile;
import app.tessera.profile.ProfileStore;
import app.tessera.settings.TerminalColors;
import app.tessera.ssh.SshHost;
import app.tessera.vault.Vault;
import javafx.beans.binding.Bindings;
import javafx.collections.ListChangeListener;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static app.tessera.i18n.Texts.tr;

/** Lists, edits and opens the saved hosts, and connects to hosts that are not saved. */
public final class HostsPane extends BorderPane {

    /** Opening more hosts than this needs a confirmation. */
    private static final int MAX_UNCONFIRMED = 5;
    /** How many names a question can show. */
    private static final int MAX_NAMES = 10;
    private static final Logger LOG = LoggerFactory.getLogger(HostsPane.class);

    private sealed interface Row {
    }

    /**
     * @param hosts     number of hosts that it has in the list, also when it is collapsed
     * @param searching during a search every result is shown, so the group cannot be collapsed
     */
    private record GroupRow(String name, int hosts, boolean collapsed, boolean searching) implements Row {
    }

    private record HostRow(HostProfile profile) implements Row {
    }

    private final ProfileStore store;
    private final CollapsedGroups groups;
    private final String defaultUser;
    private final Function<String, Optional<Path>> keyChooser;
    private final Supplier<Optional<Path>> tabbyChooser;
    private final Vault vault;
    private final Path home;
    private final Runnable onCredentials;
    private final Supplier<List<TerminalColors>> customSchemes;
    private final BiPredicate<String, String> confirmation;
    private final Consumer<List<HostProfile>> onConnect;
    private final Consumer<SshHost> onQuickConnect;

    private final TextField quick = new TextField();
    private final TextField search = new TextField();
    private final ListView<Row> list = new ListView<>();
    private final CheckBox selectAll = new CheckBox();
    private final Label error = new Label();
    private final Label notice = new Label();
    private final VBox listPage;
    /** Row of the last click, or null. Rows move when a group changes, also during a double click. */
    private Row lastClicked;

    /**
     * @param groups         groups that the list does not expand
     * @param tabbyChooser   lets the user pick a configuration of Tabby
     * @param home           home folder, where the hosts to import usually are
     * @param onCredentials  opens the window that manages the credentials
     * @param customSchemes  color schemes made by the user
     * @param confirmation   asks the user a question, given the name of the action, and returns whether to go on
     * @param onConnect      opens one or more saved hosts, in the order of the list
     * @param onFiles        opens a saved host and its files
     * @param onQuickConnect opens a host that is not saved
     */
    public HostsPane(ProfileStore store, CollapsedGroups groups, String defaultUser,
                     Function<String, Optional<Path>> keyChooser,
                     Supplier<Optional<Path>> tabbyChooser, Vault vault, Path home, Runnable onCredentials,
                     Supplier<List<TerminalColors>> customSchemes,
                     BiPredicate<String, String> confirmation, Consumer<List<HostProfile>> onConnect,
                     Consumer<HostProfile> onFiles, Consumer<SshHost> onQuickConnect) {
        this.store = store;
        this.groups = groups;
        this.defaultUser = defaultUser;
        this.keyChooser = keyChooser;
        this.tabbyChooser = tabbyChooser;
        this.vault = vault;
        this.home = home;
        this.onCredentials = onCredentials;
        this.customSchemes = customSchemes;
        this.confirmation = confirmation;
        this.onConnect = onConnect;
        this.onQuickConnect = onQuickConnect;

        quick.setId("quick-connect");
        quick.setPromptText(tr("hostsPane.quickPrompt"));
        quick.setOnAction(_ -> quickConnect());
        search.setId("host-search");
        search.setPromptText(tr("hostsPane.searchPrompt"));
        search.textProperty().subscribe((_, _) -> refresh(null));
        list.setId("host-list");
        list.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        list.setCellFactory(_ -> new Cell());
        list.setPlaceholder(new Label(tr("hostsPane.noHosts")));
        // A filter, because otherwise the list would use some of these keys itself.
        list.addEventFilter(KeyEvent.KEY_PRESSED, this::changeGroup);
        list.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) {
                event.consume();
                connect(selectedHosts());
            }
        });
        list.getSelectionModel().getSelectedItems().addListener((ListChangeListener<Row>) _ -> showSelection());
        selectAll.setId("select-all");
        selectAll.setOnAction(_ -> selectAll(selectAll.isSelected()));
        VBox.setVgrow(list, Priority.ALWAYS);
        HBox.setHgrow(quick, Priority.ALWAYS);

        var quickRow = new HBox(8, quick, button(tr("common.connect"), "quick-button", this::quickConnect));
        var edit = button(tr("common.edit"), "edit-button", () -> selected().ifPresent(this::edit));
        var duplicate = button(tr("hostsPane.duplicate"), "duplicate-button",
                () -> selected().ifPresent(this::duplicate));
        duplicate.setTooltip(new Tooltip(tr("hostsPane.duplicateHelp")));
        var delete = button(tr("common.delete"), "delete-button", () -> delete(selectedHosts()));
        delete.setTooltip(new Tooltip(tr("hostsPane.deleteHelp")));
        var connect = button(tr("common.connect"), "connect-button", () -> connect(selectedHosts()));
        connect.setTooltip(new Tooltip(tr("hostsPane.connectHelp")));
        var files = button(tr("hostsPane.files"), "files-button", () -> selected().ifPresent(onFiles));
        files.setTooltip(new Tooltip(tr("hostsPane.filesHelp")));
        var count = Bindings.createIntegerBinding(() -> selectedHosts().size(),
                list.getSelectionModel().getSelectedItems());
        var notOne = count.isNotEqualTo(1);
        connect.textProperty().bind(Bindings.createStringBinding(
                () -> count.get() > 1 ? tr("hostsPane.connectCount", count.get()) : tr("common.connect"), count));
        edit.disableProperty().bind(notOne);
        duplicate.disableProperty().bind(notOne);
        delete.textProperty().bind(Bindings.createStringBinding(
                () -> count.get() > 1 ? tr("hostsPane.deleteCount", count.get()) : tr("common.delete"), count));
        delete.disableProperty().bind(count.isEqualTo(0));
        connect.disableProperty().bind(count.isEqualTo(0));
        files.disableProperty().bind(notOne);
        var buttons = new HBox(8, button(tr("hostsPane.newButton"), "new-button",
                () -> showEditor(tr("hostsPane.newHost"), null, null)), edit, duplicate, delete,
                button(tr("hostsPane.importButton"), "import-button", this::importHosts), spacer(), files, connect);
        listPage = new VBox(8, new Label(tr("hostsPane.quick")), quickRow, new Label(tr("hostsPane.saved")),
                search, selectAll, list, notice, buttons);

        notice.setId("host-notice");
        notice.managedProperty().bind(notice.textProperty().isNotEmpty());
        error.setId("host-error");
        error.getStyleClass().add("form-error");
        error.setWrapText(true);
        error.setMinHeight(USE_PREF_SIZE);
        error.managedProperty().bind(error.textProperty().isNotEmpty());
        getStyleClass().add("hosts-pane");
        getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
        setBottom(error);
        showList(null);
    }

    /** Shows the hosts again, after something else changed them in the store. */
    public void reload() {
        refresh(null);
    }

    private void showList(HostProfile toSelect) {
        notice.setText("");
        error.setText("");
        refresh(toSelect);
        setCenter(listPage);
    }

    private void refresh(HostProfile toSelect) {
        var wanted = toSelect != null ? List.of(toSelect) : selectedHosts();
        var words = search.getText().toLowerCase(Locale.ROOT).strip().split("\\s+");
        if (toSelect != null && groups.contains(toSelect.group())) {
            collapse(toSelect.group(), false);
        }
        boolean searching = !search.getText().isBlank();
        // The hosts are sorted by group.
        var shown = new LinkedHashMap<String, List<HostProfile>>();
        store.hosts().stream().filter(profile -> matches(profile, words)).forEach(profile ->
                shown.computeIfAbsent(profile.group().toLowerCase(Locale.ROOT), _ -> new ArrayList<>()).add(profile));
        var rows = new ArrayList<Row>();
        for (var hosts : shown.values()) {
            var group = hosts.getFirst().group();
            boolean collapsed = !group.isEmpty() && !searching && groups.contains(group);
            if (!group.isEmpty()) {
                rows.add(new GroupRow(group, hosts.size(), collapsed, searching));
            }
            // A host that cannot be seen must not be in the list: it could be selected, then deleted.
            if (!collapsed) {
                hosts.forEach(host -> rows.add(new HostRow(host)));
            }
        }
        list.getSelectionModel().clearSelection();
        list.getItems().setAll(rows);
        wanted.stream().map(HostRow::new).filter(rows::contains).forEach(list.getSelectionModel()::select);
        showSelection();
    }

    private void collapse(String group, boolean collapsed) {
        groups.set(group, collapsed, store.hosts().stream().map(HostProfile::group).toList());
    }

    /** The hosts that are still shown stay selected, and so does the row of the group. */
    private void toggle(GroupRow group) {
        if (group.searching()) {
            return;
        }
        boolean selected = list.getSelectionModel().getSelectedItems().contains(group);
        collapse(group.name(), !group.collapsed());
        refresh(null);
        for (int index = 0; index < list.getItems().size(); index++) {
            if (list.getItems().get(index) instanceof GroupRow row && row.name().equals(group.name())) {
                if (selected) {
                    list.getSelectionModel().select(index);
                }
                list.getFocusModel().focus(index);
            }
        }
    }

    private void changeGroup(KeyEvent event) {
        if (!(list.getFocusModel().getFocusedItem() instanceof GroupRow group) || event.isShiftDown()
                || event.isControlDown() || event.isAltDown() || event.isMetaDown()) {
            return;
        }
        boolean change = switch (event.getCode()) {
            case LEFT -> !group.collapsed();
            case RIGHT -> group.collapsed();
            case SPACE -> true;
            // With selected hosts, this key connects to them.
            case ENTER -> selectedHosts().isEmpty();
            default -> false;
        };
        if (change) {
            event.consume();
            toggle(group);
        }
    }

    /** Indexes of the hosts in the list. Other hosts can be hidden by the search or in a collapsed group. */
    private int[] hostRows() {
        return IntStream.range(0, list.getItems().size())
                .filter(index -> list.getItems().get(index) instanceof HostRow).toArray();
    }

    private void selectAll(boolean select) {
        var selection = list.getSelectionModel();
        selection.clearSelection();
        var rows = hostRows();
        if (select && rows.length > 0) {
            selection.selectIndices(rows[0], rows);
        }
        showSelection();
    }

    private void showSelection() {
        int total = hostRows().length;
        int selected = selectedHosts().size();
        selectAll.setText(tr("hostsPane.selectAll", total));
        selectAll.setDisable(total == 0);
        selectAll.setSelected(total > 0 && selected == total);
        selectAll.setIndeterminate(selected > 0 && selected < total);
    }

    private static boolean matches(HostProfile profile, String[] words) {
        var text = String.join(" ", profile.name(), profile.group(), profile.host(), profile.user())
                .toLowerCase(Locale.ROOT);
        return Stream.of(words).allMatch(text::contains);
    }

    /** The selected host, if there is only one. */
    private Optional<HostProfile> selected() {
        var hosts = selectedHosts();
        return hosts.size() == 1 ? Optional.of(hosts.getFirst()) : Optional.empty();
    }

    /** The selected hosts, in the order of the list. A selection can also contain the names of groups. */
    private List<HostProfile> selectedHosts() {
        return list.getSelectionModel().getSelectedItems().stream()
                .filter(HostRow.class::isInstance).map(row -> ((HostRow) row).profile())
                .toList();
    }

    private void connect(List<HostProfile> hosts) {
        if (!hosts.isEmpty() && (hosts.size() <= MAX_UNCONFIRMED || confirmation.test(
                tr("hostsPane.confirmConnect", hosts.size()), tr("common.connect")))) {
            onConnect.accept(hosts);
        }
    }

    private void quickConnect() {
        attempt(() -> onQuickConnect.accept(SshHost.parse(quick.getText(), defaultUser)));
    }

    private void edit(HostProfile profile) {
        showEditor(tr("hostsPane.editHost"), profile, profile);
    }

    /** The copy is saved only if the user confirms it. */
    private void duplicate(HostProfile profile) {
        showEditor(tr("hostsPane.duplicateHost"), store.duplicate(profile), profile);
    }

    /**
     * @param initial  contents of the form, or null for an empty one
     * @param selected host to select in the list if the user cancels, or null
     */
    private void showEditor(String heading, HostProfile initial, HostProfile selected) {
        error.setText("");
        var editor = new HostEditor(initial, store.hosts(), defaultUser, keyChooser,
                vault::credentials, onCredentials, customSchemes.get());
        var title = new Label(heading);
        title.getStyleClass().add("page-title");
        var note = new Label(tr("hostsPane.loginNote"));
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        var save = button(tr("common.save"), "save-button", () -> attempt(() -> {
            var changed = editor.toProfile();
            store.save(changed);
            showList(changed);
        }));
        save.setDefaultButton(true);
        var cancel = button(tr("common.cancel"), "cancel-button", () -> showList(selected));
        cancel.setCancelButton(true);
        var form = new ScrollPane(editor);
        form.setFitToWidth(true);
        var general = new VBox(8, form, note);
        var tabs = new TabPane(new Tab(tr("hostsPane.general"), general),
                new Tab(tr("hostsPane.colors"), editor.colors()));
        tabs.getTabs().forEach(tab -> tab.getContent().getStyleClass().add("host-tab"));
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        VBox.setVgrow(form, Priority.ALWAYS);
        VBox.setVgrow(tabs, Priority.ALWAYS);
        setCenter(new VBox(12, title, tabs, new HBox(8, spacer(), cancel, save)));
        // The fields of a tab can have the focus only after its skin is created.
        tabs.applyCss();
        editor.focusFirst();
    }

    private void importHosts() {
        error.setText("");
        setCenter(new ImportPane(store, vault, home, defaultUser, tabbyChooser, summary -> {
            search.clear();
            showList(null);
            notice.setText(summary);
        }, () -> showList(null)));
    }

    /** Deletes all the given hosts, or none of them. */
    private void delete(List<HostProfile> hosts) {
        if (!hosts.isEmpty() && confirmation.test(deleteQuestion(hosts), tr("common.delete"))) {
            attempt(() -> {
                store.deleteAll(hosts.stream().map(HostProfile::id).collect(Collectors.toSet()));
                showList(null);
            });
        }
    }

    private static String deleteQuestion(List<HostProfile> hosts) {
        if (hosts.size() == 1) {
            return tr("hostsPane.confirmDelete", hosts.getFirst().name());
        }
        var names = hosts.stream().limit(MAX_NAMES).map(HostProfile::name).collect(Collectors.joining(", "));
        int others = hosts.size() - MAX_NAMES;
        return others > 0 ? tr("hostsPane.confirmDeleteMore", hosts.size(), names, others)
                : tr("hostsPane.confirmDeleteAll", hosts.size(), names);
    }

    private interface Action {
        void run() throws IOException;
    }

    private void attempt(Action action) {
        error.setText("");
        try {
            action.run();
        } catch (IllegalArgumentException e) {
            error.setText(e.getMessage());
        } catch (IOException e) {
            LOG.warn("Could not save the hosts", e);
            error.setText(tr("hostsPane.notSaved", e.getMessage()));
        }
    }

    private static Button button(String text, String id, Runnable action) {
        var button = new Button(text);
        button.setId(id);
        button.setMinWidth(USE_PREF_SIZE);
        button.setOnAction(_ -> action.run());
        return button;
    }

    private static Region spacer() {
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    private final class Cell extends ListCell<Row> {

        /** Shows whether the row is selected, and changes it without changing the other rows. */
        private final CheckBox choice = new CheckBox();
        private final StackPane choiceArea = new StackPane(choice);
        private final StackPane arrow = new StackPane();

        private Cell() {
            setAlignment(Pos.CENTER_LEFT);
            choice.setFocusTraversable(false);
            selectedProperty().subscribe(choice::setSelected);
            choice.setOnAction(_ -> {
                if (choice.isSelected()) {
                    list.getSelectionModel().select(getIndex());
                } else {
                    list.getSelectionModel().clearSelection(getIndex());
                }
                list.requestFocus();
            });
            // A click on the row would select only that row, and a double click would connect. The
            // checkbox ignores consumed events, so they stop only after it has received them.
            for (var type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
                choiceArea.addEventHandler(type, MouseEvent::consume);
            }
            arrow.getStyleClass().add("group-arrow");
            // A click on a group only expands or collapses it: the selected hosts must stay selected.
            addEventFilter(MouseEvent.ANY, event -> {
                if (!(getItem() instanceof GroupRow group) || event.getButton() != MouseButton.PRIMARY) {
                    return;
                }
                var type = event.getEventType();
                if (type == MouseEvent.MOUSE_PRESSED || type == MouseEvent.MOUSE_RELEASED) {
                    event.consume();
                } else if (type == MouseEvent.MOUSE_CLICKED) {
                    event.consume();
                    lastClicked = null;
                    if (event.isStillSincePress()) {
                        list.requestFocus();
                        toggle(group);
                    }
                }
            });
            setOnMouseClicked(event -> {
                boolean sameRow = getItem() != null && getItem().equals(lastClicked);
                lastClicked = getItem();
                if (sameRow && event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2
                        // These keys change the selection, also with quick clicks.
                        && !event.isShortcutDown() && !event.isShiftDown()
                        && getItem() instanceof HostRow(var profile)) {
                    connect(List.of(profile));
                }
            });
        }

        @Override
        protected void updateItem(Row row, boolean empty) {
            super.updateItem(row, empty);
            getStyleClass().removeAll(List.of("group-row"));
            setAccessibleText(null);
            switch (empty ? null : row) {
                case null -> {
                    setText(null);
                    setGraphic(null);
                }
                case GroupRow(var name, int hosts, boolean collapsed, boolean searching) -> {
                    setText(name + " (" + hosts + ")");
                    setAccessibleText(searching ? getText() : collapsed
                            ? tr("hostsPane.collapsed", getText()) : tr("hostsPane.expanded", getText()));
                    arrow.getChildren().setAll(Icons.icon(collapsed
                            ? FontAwesomeSolid.CHEVRON_RIGHT : FontAwesomeSolid.CHEVRON_DOWN));
                    setGraphic(searching ? null : arrow);
                    getStyleClass().add("group-row");
                }
                case HostRow(var profile) -> {
                    setText(profile.name() + "   " + profile.label());
                    setGraphic(choiceArea);
                    choice.setAccessibleText(tr("hostsPane.select", profile.name()));
                }
            }
        }
    }
}
