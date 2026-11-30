package app.tessera.ui;

import app.tessera.profile.HostProfile;
import app.tessera.profile.ProfileStore;
import app.tessera.ssh.SshHost;
import app.tessera.vault.Vault;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** Lists, edits and opens the saved hosts, and connects to hosts that are not saved. */
public final class HostsPane extends BorderPane {

    private static final Logger LOG = LoggerFactory.getLogger(HostsPane.class);

    private sealed interface Row {
    }

    private record GroupRow(String name) implements Row {
    }

    private record HostRow(HostProfile profile) implements Row {
    }

    private final ProfileStore store;
    private final String defaultUser;
    private final Function<String, Optional<Path>> keyChooser;
    private final Supplier<Optional<Path>> tabbyChooser;
    private final Vault vault;
    private final Path home;
    private final Runnable onCredentials;
    private final Predicate<String> confirmation;
    private final Consumer<HostProfile> onConnect;
    private final Consumer<SshHost> onQuickConnect;

    private final TextField quick = new TextField();
    private final TextField search = new TextField();
    private final ListView<Row> list = new ListView<>();
    private final Label error = new Label();
    private final Label notice = new Label();
    private final VBox listPage;

    /**
     * @param tabbyChooser   lets the user pick a configuration of Tabby
     * @param home           home folder, where the hosts to import usually are
     * @param onCredentials  opens the window that manages the credentials
     * @param confirmation asks the user a question and returns whether to go on
     * @param onConnect      opens a saved host
     * @param onFiles        opens a saved host and its files
     * @param onQuickConnect opens a host that is not saved
     */
    public HostsPane(ProfileStore store, String defaultUser, Function<String, Optional<Path>> keyChooser,
                     Supplier<Optional<Path>> tabbyChooser, Vault vault, Path home, Runnable onCredentials,
                     Predicate<String> confirmation, Consumer<HostProfile> onConnect,
                     Consumer<HostProfile> onFiles, Consumer<SshHost> onQuickConnect) {
        this.store = store;
        this.defaultUser = defaultUser;
        this.keyChooser = keyChooser;
        this.tabbyChooser = tabbyChooser;
        this.vault = vault;
        this.home = home;
        this.onCredentials = onCredentials;
        this.confirmation = confirmation;
        this.onConnect = onConnect;
        this.onQuickConnect = onQuickConnect;

        quick.setId("quick-connect");
        quick.setPromptText("utente@host:porta");
        quick.setOnAction(_ -> quickConnect());
        search.setId("host-search");
        search.setPromptText("Cerca per nome, gruppo, host o utente");
        search.textProperty().subscribe((_, _) -> refresh(null));
        list.setId("host-list");
        list.setCellFactory(_ -> new Cell());
        list.setPlaceholder(new Label("Nessun host"));
        list.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) {
                event.consume();
                selected().ifPresent(this::connect);
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);
        HBox.setHgrow(quick, Priority.ALWAYS);

        var quickRow = new HBox(8, quick, button("Connetti", "quick-button", this::quickConnect));
        var edit = button("Modifica", "edit-button", () -> selected().ifPresent(this::edit));
        var duplicate = button("Duplica", "duplicate-button", () -> selected().ifPresent(this::duplicate));
        duplicate.setTooltip(new Tooltip("Crea un nuovo host con le stesse impostazioni"));
        var delete = button("Elimina", "delete-button", () -> selected().ifPresent(this::delete));
        var connect = button("Connetti", "connect-button", () -> selected().ifPresent(this::connect));
        var files = button("File", "files-button", () -> selected().ifPresent(onFiles));
        files.setTooltip(new Tooltip("Apre l'host con il gestore file"));
        var noHost = list.getSelectionModel().selectedItemProperty().map(row -> !(row instanceof HostRow)).orElse(true);
        edit.disableProperty().bind(noHost);
        duplicate.disableProperty().bind(noHost);
        delete.disableProperty().bind(noHost);
        connect.disableProperty().bind(noHost);
        files.disableProperty().bind(noHost);
        var buttons = new HBox(8, button("Nuovo", "new-button", () -> showEditor("Nuovo host", null, null)), edit,
                duplicate, delete,
                button("Importa…", "import-button", this::importHosts), spacer(), files, connect);
        listPage = new VBox(8, new Label("Connessione rapida"), quickRow, new Label("Host salvati"),
                search, list, notice, buttons);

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

    private void showList(HostProfile toSelect) {
        notice.setText("");
        error.setText("");
        refresh(toSelect);
        setCenter(listPage);
    }

    private void refresh(HostProfile toSelect) {
        var wanted = toSelect != null ? Optional.of(toSelect) : selected();
        var words = search.getText().toLowerCase(Locale.ROOT).strip().split("\\s+");
        var rows = new ArrayList<Row>();
        String group = "";
        for (var profile : store.hosts()) {
            if (!matches(profile, words)) {
                continue;
            }
            if (!profile.group().equalsIgnoreCase(group)) {
                group = profile.group();
                rows.add(new GroupRow(group));
            }
            rows.add(new HostRow(profile));
        }
        list.getItems().setAll(rows);
        wanted.map(HostRow::new).filter(rows::contains).ifPresentOrElse(
                row -> list.getSelectionModel().select(row),
                () -> list.getSelectionModel().clearSelection());
    }

    private static boolean matches(HostProfile profile, String[] words) {
        var text = String.join(" ", profile.name(), profile.group(), profile.host(), profile.user())
                .toLowerCase(Locale.ROOT);
        return Stream.of(words).allMatch(text::contains);
    }

    private Optional<HostProfile> selected() {
        return list.getSelectionModel().getSelectedItem() instanceof HostRow(var profile)
                ? Optional.of(profile)
                : Optional.empty();
    }

    private void connect(HostProfile profile) {
        onConnect.accept(profile);
    }

    private void quickConnect() {
        attempt(() -> onQuickConnect.accept(SshHost.parse(quick.getText(), defaultUser)));
    }

    private void edit(HostProfile profile) {
        showEditor("Modifica host", profile, profile);
    }

    /** The copy is saved only if the user confirms it. */
    private void duplicate(HostProfile profile) {
        showEditor("Duplica host", store.duplicate(profile), profile);
    }

    /**
     * @param initial  contents of the form, or null for an empty one
     * @param selected host to select in the list if the user cancels, or null
     */
    private void showEditor(String heading, HostProfile initial, HostProfile selected) {
        error.setText("");
        var editor = new HostEditor(initial, store.hosts(), defaultUser, keyChooser,
                vault::credentials, onCredentials);
        var title = new Label(heading);
        title.getStyleClass().add("page-title");
        var note = new Label("Con una credenziale, utente e accesso vengono dal vault. "
                + "Altrimenti password e passphrase ti saranno chieste quando ti connetti.");
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        var save = button("Salva", "save-button", () -> attempt(() -> {
            var changed = editor.toProfile();
            store.save(changed);
            showList(changed);
        }));
        save.setDefaultButton(true);
        var cancel = button("Annulla", "cancel-button", () -> showList(selected));
        cancel.setCancelButton(true);
        var form = new ScrollPane(editor);
        form.setFitToWidth(true);
        VBox.setVgrow(form, Priority.ALWAYS);
        setCenter(new VBox(12, title, form, note, new HBox(8, spacer(), cancel, save)));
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

    private void delete(HostProfile profile) {
        if (confirmation.test("Eliminare l'host \"" + profile.name() + "\"? Non si può annullare.")) {
            attempt(() -> {
                store.delete(profile.id());
                showList(null);
            });
        }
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
            error.setText("Salvataggio non riuscito: " + e.getMessage());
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

        private Cell() {
            setAlignment(Pos.CENTER_LEFT);
            setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2
                        && getItem() instanceof HostRow(var profile)) {
                    connect(profile);
                }
            });
        }

        @Override
        protected void updateItem(Row row, boolean empty) {
            super.updateItem(row, empty);
            getStyleClass().removeAll(List.of("group-row"));
            switch (empty ? null : row) {
                case null -> setText(null);
                case GroupRow(var name) -> {
                    setText(name);
                    getStyleClass().add("group-row");
                }
                case HostRow(var profile) -> setText(profile.name() + "   " + profile.label());
            }
        }
    }
}
