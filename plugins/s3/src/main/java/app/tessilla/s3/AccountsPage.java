package app.tessilla.s3;

import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static app.tessilla.s3.Strings.tr;

/**
 * The page of the settings with the accounts. Changes are saved with the button, and when the settings
 * close.
 */
final class AccountsPage extends BorderPane implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(AccountsPage.class);

  private final Accounts accounts;
  private final Function<Account, S3Store> stores;
  private final ListView<Account> list = new ListView<>();
  private final TextField name = field("s3-name", tr("account.namePrompt"));
  private final TextField endpoint = field("s3-endpoint", tr("account.endpointPrompt"));
  private final TextField region = field("s3-region", tr("account.regionPrompt"));
  private final RadioButton useProfile = new RadioButton(tr("account.useProfile"));
  private final RadioButton useKeys = new RadioButton(tr("account.useKeys"));
  private final ComboBox<String> profile = new ComboBox<>();
  private final TextField accessKey = field("s3-access-key", "");
  private final PasswordField secretKey = new PasswordField();
  private final TextField bucket = field("s3-bucket", tr("account.bucketPrompt"));
  private final CheckBox pathStyle = new CheckBox(tr("account.pathStyle"));
  private final Label status = new Label();
  private final GridPane form = new GridPane(8, 8);
  /**
   * The account shown in the form, or null.
   */
  private Account shown;
  private boolean changed;
  private boolean closed;

  AccountsPage(Accounts accounts, AwsProfiles profiles, Function<Account, S3Store> stores) {
    this.accounts = accounts;
    this.stores = stores;
    setPadding(new Insets(12));
    list.setId("s3-accounts");
    list.setItems(FXCollections.observableArrayList(accounts.all()));
    list.setCellFactory(_ -> new ListCell<>() {
      @Override
      protected void updateItem(Account account, boolean empty) {
        super.updateItem(account, empty);
        setText(empty || account == null ? null : account.label());
      }
    });
    list.setPrefWidth(200);
    list.getSelectionModel().selectedItemProperty().subscribe((before, now) -> {
      if (before != null && before == shown) {
        apply();
      }
      show(now);
    });

    var add = new Button(tr("account.add"));
    add.setId("s3-add");
    add.setOnAction(_ -> addAccount());
    var remove = new Button(tr("account.remove"));
    remove.setId("s3-remove");
    remove.disableProperty().bind(list.getSelectionModel().selectedItemProperty().isNull());
    remove.setOnAction(_ -> {
      var selected = list.getSelectionModel().getSelectedItem();
      shown = null;
      list.getItems().remove(selected);
      changed = true;
    });
    var listButtons = new HBox(6, add, remove);
    var left = new VBox(8, list, listButtons);
    VBox.setVgrow(list, Priority.ALWAYS);

    var credentials = new ToggleGroup();
    useProfile.setToggleGroup(credentials);
    useKeys.setToggleGroup(credentials);
    useProfile.setId("s3-use-profile");
    useKeys.setId("s3-use-keys");
    profile.setEditable(true);
    profile.setId("s3-profile");
    try {
      profile.getItems().setAll(profiles.names());
    } catch (IOException e) {
      LOG.debug("Could not read the profiles of AWS", e);
    }
    secretKey.setId("s3-secret-key");
    pathStyle.setId("s3-path-style");
    profile.disableProperty().bind(useKeys.selectedProperty());
    accessKey.disableProperty().bind(useProfile.selectedProperty());
    secretKey.disableProperty().bind(useProfile.selectedProperty());
    List.of(name, endpoint, region, accessKey, secretKey, bucket)
        .forEach(field -> field.textProperty().subscribe((_, _) -> changed = true));
    profile.valueProperty().subscribe((_, _) -> changed = true);
    credentials.selectedToggleProperty().subscribe((_, _) -> changed = true);
    pathStyle.selectedProperty().subscribe((_, _) -> changed = true);

    int row = 0;
    form.addRow(row++, new Label(tr("account.name")), name);
    form.addRow(row++, new Label(tr("account.endpoint")), endpoint);
    form.addRow(row++, new Label(tr("account.region")), region);
    form.addRow(row++, new Label(tr("account.credentials")), new VBox(6, useProfile, profile, useKeys));
    form.addRow(row++, new Label(tr("account.accessKey")), accessKey);
    form.addRow(row++, new Label(tr("account.secretKey")), secretKey);
    form.addRow(row++, new Label(tr("account.bucket")), bucket);
    form.add(pathStyle, 1, row++);
    var help = new Label(tr("account.help"));
    help.setWrapText(true);
    form.add(help, 0, row++, 2, 1);
    var labels = new ColumnConstraints();
    var fields = new ColumnConstraints();
    fields.setHgrow(Priority.ALWAYS);
    form.getColumnConstraints().addAll(labels, fields);
    profile.setMaxWidth(Double.MAX_VALUE);

    var save = new Button(tr("account.save"));
    save.setId("s3-save");
    save.setDefaultButton(true);
    save.setOnAction(_ -> save());
    var test = new Button(tr("account.test"));
    test.setId("s3-test");
    test.setOnAction(_ -> test());
    status.setId("s3-status");
    status.setWrapText(true);
    var actions = new HBox(6, save, test);
    var right = new VBox(12, form, actions, status);
    right.setPadding(new Insets(0, 0, 0, 12));
    right.disableProperty().bind(list.getSelectionModel().selectedItemProperty().isNull());
    setLeft(left);
    setCenter(new ScrollPane(right) {
      {
        setFitToWidth(true);
      }
    });
    if (!list.getItems().isEmpty()) {
      list.getSelectionModel().selectFirst();
    } else {
      show(null);
    }
  }

  /**
   * Adds a new account and lets the user write its name.
   */
  void addAccount() {
    apply();
    var created = Account.create(tr("account.newName"));
    list.getItems().add(created);
    changed = true;
    list.getSelectionModel().select(created);
    Platform.runLater(() -> {
      name.requestFocus();
      name.selectAll();
    });
  }

  private static TextField field(String id, String prompt) {
    var field = new TextField();
    field.setId(id);
    field.setPromptText(prompt);
    return field;
  }

  private void show(Account account) {
    boolean wasChanged = changed;
    shown = account;
    var empty = account == null ? Account.create("") : account;
    name.setText(empty.name());
    endpoint.setText(empty.endpoint());
    region.setText(empty.region());
    (empty.profile().isEmpty() ? useKeys : useProfile).setSelected(true);
    profile.setValue(empty.profile().isEmpty() ? "default" : empty.profile());
    accessKey.setText(empty.accessKey());
    secretKey.setText(empty.secretKey());
    bucket.setText(empty.bucket());
    pathStyle.setSelected(empty.pathStyle());
    status.setText("");
    changed = wasChanged;
  }

  /**
   * The account as the form shows it.
   */
  private Account fromForm() {
    var chosenProfile = profile.getEditor().getText() == null ? "" : profile.getEditor().getText().strip();
    return new Account(shown.id(), name.getText(), endpoint.getText(), region.getText(),
        useProfile.isSelected() ? (chosenProfile.isEmpty() ? "default" : chosenProfile) : "",
        accessKey.getText(), secretKey.getText(), bucket.getText(), pathStyle.isSelected());
  }

  /**
   * Puts what the form shows in the list.
   */
  private void apply() {
    if (shown == null) {
      return;
    }
    int index = list.getItems().indexOf(shown);
    if (index < 0) {
      return;
    }
    var updated = fromForm();
    shown = updated;
    list.getItems().set(index, updated);
  }

  private boolean save() {
    apply();
    for (var account : list.getItems()) {
      var problem = account.problem();
      if (!problem.isEmpty()) {
        list.getSelectionModel().select(account);
        status.setText(tr("account.notSaved", account.label(), problem));
        return false;
      }
    }
    try {
      accounts.save(new ArrayList<>(list.getItems()));
      changed = false;
      status.setText(tr("account.saved"));
      return true;
    } catch (IOException e) {
      LOG.warn("Could not save the accounts of S3", e);
      status.setText(tr("account.saveFailed", e.getMessage()));
      return false;
    }
  }

  /**
   * Opens the folder shown first, on another thread.
   */
  private void test() {
    if (shown == null) {
      return;
    }
    apply();
    var account = shown;
    var problem = account.problem();
    if (!problem.isEmpty()) {
      status.setText(problem);
      return;
    }
    status.setText(tr("account.testing"));
    Thread.ofVirtual().name("s3-test").start(() -> {
      String result;
      try (var connection = stores.apply(account).open()) {
        result = tr("account.testPassed", connection.list(connection.home()).size());
      } catch (IOException | RuntimeException e) {
        result = tr("account.testFailed", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
      }
      var shownResult = result;
      Platform.runLater(() -> {
        if (!closed && shown != null && shown.id().equals(account.id())) {
          status.setText(shownResult);
        }
      });
    });
  }

  /**
   * The settings closed: what changed is saved, if it can be.
   */
  @Override
  public void close() {
    closed = true;
    apply();
    if (changed && list.getItems().stream().allMatch(account -> account.problem().isEmpty())) {
      try {
        accounts.save(new ArrayList<>(list.getItems()));
      } catch (IOException e) {
        LOG.warn("Could not save the accounts of S3", e);
      }
    }
  }
}
