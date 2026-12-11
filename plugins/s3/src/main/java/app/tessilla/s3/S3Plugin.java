package app.tessilla.s3;

import app.tessilla.plugin.api.AppWindow;
import app.tessilla.plugin.api.Dialogs;
import app.tessilla.plugin.api.PluginContext;
import app.tessilla.plugin.api.TessillaPlugin;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.MouseButton;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;
import org.kordamp.ikonli.javafx.FontIcon;

import java.util.Optional;

import static app.tessilla.s3.Strings.tr;

/**
 * The buckets of Amazon S3, and of the services compatible with it, in tabs of Tessilla. Each account
 * opens in a tab with the local files beside it.
 */
public final class S3Plugin implements TessillaPlugin {

  private static final String STYLES = S3Plugin.class.getResource("s3.css").toExternalForm();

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
    return new S3Store(account, profiles, dialogs);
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
      if (offerAccount(window)) {
        addAccount(window);
      }
      return;
    }
    var chosen = all.size() == 1 ? Optional.of(all.getFirst()) : choose(window);
    chosen.ifPresent(account -> window.openFiles(store(account)));
  }

  /**
   * There is no account yet: not a problem, only the first step.
   */
  private boolean offerAccount(AppWindow window) {
    var dialog = noAccount(window.stage(), dialogs);
    return dialog.showAndWait().filter(button -> button.getButtonData() == ButtonBar.ButtonData.OK_DONE)
        .isPresent();
  }

  static Dialog<ButtonType> noAccount(Window owner, Dialogs dialogs) {
    var dialog = new Dialog<ButtonType>();
    dialog.initOwner(owner);
    dialog.setTitle(tr("open.title"));
    var title = new Label(tr("open.none"));
    title.setStyle("-fx-font-size: 1.25em; -fx-font-weight: bold;");
    var help = new Label(tr("open.noneHelp"));
    help.setWrapText(true);
    var text = new VBox(8, title, help);
    HBox.setHgrow(text, Priority.ALWAYS);
    // In the header, the stylesheet of the dialogs would replace the font of the icon.
    var content = new HBox(18, cloud(), text);
    content.setAlignment(Pos.TOP_LEFT);
    content.setPadding(new Insets(8, 4, 4, 4));
    dialog.getDialogPane().setContent(content);
    dialog.getDialogPane().getStylesheets().add(STYLES);
    dialog.getDialogPane().getButtonTypes().addAll(new ButtonType(tr("open.add"), ButtonBar.ButtonData.OK_DONE),
        new ButtonType(tr("open.later"), ButtonBar.ButtonData.CANCEL_CLOSE));
    dialog.getDialogPane().setPrefWidth(460);
    dialogs.style(dialog.getDialogPane().getScene());
    return dialog;
  }

  /**
   * The symbol of the plugin, in the colors of the theme, for a scene with {@link #STYLES}.
   */
  static FontIcon cloud() {
    var icon = new FontIcon(FontAwesomeSolid.CLOUD);
    // Sized by a stylesheet, like the icons of Tessilla: a size set in code or inline loses the font.
    icon.getStyleClass().add("s3-cloud");
    return icon;
  }

  /**
   * Shows the accounts in a window of their own; once one is saved, opens it.
   */
  private void addAccount(AppWindow window) {
    var page = new AccountsPage(accounts, profiles, this::store);
    page.addAccount();
    var stage = new Stage();
    stage.initOwner(window.stage());
    stage.initModality(Modality.WINDOW_MODAL);
    stage.setTitle(tr("settings.title"));
    stage.setScene(dialogs.style(new Scene(page, 760, 520)));
    stage.setOnHidden(_ -> {
      page.close();
      if (!accounts.all().isEmpty()) {
        open(window);
      }
    });
    stage.show();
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
