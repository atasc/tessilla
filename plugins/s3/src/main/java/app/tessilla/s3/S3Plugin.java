package app.tessilla.s3;

import app.tessilla.plugin.api.AppWindow;
import app.tessilla.plugin.api.Dialogs;
import app.tessilla.plugin.api.PluginContext;
import app.tessilla.plugin.api.TessillaPlugin;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.MouseButton;

import java.util.Optional;

import static app.tessilla.s3.Strings.tr;

/**
 * The buckets of Amazon S3, and of the services compatible with it, in tabs of Tessilla. Each account
 * opens in a tab with the local files beside it.
 */
public final class S3Plugin implements TessillaPlugin {

  private final AwsProfiles profiles = AwsProfiles.ofUser();
  private Accounts accounts;
  private Dialogs dialogs;

  @Override
  public void start(PluginContext context) throws Exception {
    Strings.use(context.texts());
    dialogs = context.dialogs();
    var store = context.store();
    accounts = new Accounts(store.configFolder().resolve("accounts.json"), store::writePrivately);
    // Saved as s3.open: the name must never change.
    var open = context.commands().register("open", tr("command.open"), "", this::open);
    context.toolbar().add(open, "☁");
    context.sessions().restoreFiles(S3Store.KEY_PREFIX, this::restore);
    context.settings().add(tr("settings.title"), () -> new AccountsPage(accounts, profiles, this::store));
  }

  S3Store store(Account account) {
    return new S3Store(account, profiles);
  }

  private S3Store restore(String key) {
    var id = key.substring(S3Store.KEY_PREFIX.length());
    return store(accounts.find(id).orElseThrow(() -> new IllegalArgumentException(tr("account.missing"))));
  }

  /**
   * Opens the files of an account, asking which one if there are more.
   */
  private void open(AppWindow window) {
    var all = accounts.all();
    if (all.isEmpty()) {
      dialogs.showError(window.stage(), tr("open.none"), tr("open.noneHelp"));
      return;
    }
    var chosen = all.size() == 1 ? Optional.of(all.getFirst()) : choose(window);
    chosen.ifPresent(account -> window.openFiles(store(account)));
  }

  private Optional<Account> choose(AppWindow window) {
    var list = new ListView<Account>();
    list.getItems().setAll(accounts.all());
    list.setCellFactory(_ -> new ListCell<>() {
      @Override
      protected void updateItem(Account account, boolean empty) {
        super.updateItem(account, empty);
        setText(empty || account == null ? null : account.label());
      }
    });
    list.getSelectionModel().selectFirst();
    list.setPrefHeight(240);
    var dialog = new Dialog<Account>();
    dialog.initOwner(window.stage());
    dialog.setTitle(tr("open.title"));
    dialog.setHeaderText(tr("open.choose"));
    dialog.getDialogPane().setContent(list);
    dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
    dialogs.style(dialog.getDialogPane().getScene());
    dialog.setResultConverter(button -> button == ButtonType.OK ? list.getSelectionModel().getSelectedItem() : null);
    list.setOnMouseClicked(event -> {
      if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2
          && list.getSelectionModel().getSelectedItem() != null) {
        dialog.setResult(list.getSelectionModel().getSelectedItem());
        dialog.close();
      }
    });
    list.requestFocus();
    return dialog.showAndWait();
  }
}
