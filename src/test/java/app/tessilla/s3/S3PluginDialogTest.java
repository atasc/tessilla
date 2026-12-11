package app.tessilla.s3;

import app.tessilla.plugin.api.Dialogs;
import app.tessilla.testing.Fx;
import app.tessilla.ui.Themes;
import javafx.scene.Scene;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.stage.Window;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.kordamp.ikonli.javafx.FontIcon;

import java.util.List;

import static app.tessilla.testing.Fx.get;
import static app.tessilla.testing.Fx.run;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Without accounts, the plugin offers to add one: it is not an error.
 */
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class S3PluginDialogTest {

  @BeforeAll
  static void startToolkit() throws Exception {
    Fx.start();
  }

  @Test
  void offersToAddAnAccount() throws Exception {
    var themes = new Themes();
    Dialogs dialogs = new Dialogs() {
      @Override
      public boolean confirm(Window owner, String question, String action) {
        throw new UnsupportedOperationException();
      }

      @Override
      public void showError(Window owner, String header, String details) {
        fail("Not an error");
      }

      @Override
      public Scene style(Scene scene) {
        return themes.install(scene);
      }
    };
    Dialog<ButtonType> dialog = get(() -> S3Plugin.noAccount(null, dialogs));
    assertNotNull(get(() -> dialog.getDialogPane().lookup(".ikonli-font-icon")));
    assertEquals(List.of("Aggiungi un account…", "Non ora"), get(() -> dialog.getDialogPane().getButtonTypes()
        .stream().map(ButtonType::getText).toList()));
    assertEquals(ButtonBar.ButtonData.OK_DONE, get(() -> dialog.getDialogPane().getButtonTypes().getFirst()
        .getButtonData()));
    run(dialog::show);
    Fx.save(Fx.snapshot(get(dialog::getDialogPane)), "s3-no-account");
    run(dialog::close);
  }

  @Test
  void addsTheFirstAccount(@org.junit.jupiter.api.io.TempDir java.nio.file.Path folder) throws Exception {
    var accounts = new Accounts(folder.resolve("accounts.json"), java.nio.file.Files::write);
    var profiles = new AwsProfiles(folder.resolve("credentials"), folder.resolve("config"));
    var page = get(() -> new AccountsPage(accounts, profiles, account -> new S3Store(account, profiles)));
    var stage = get(() -> {
      page.addAccount();
      var window = new javafx.stage.Stage();
      window.setScene(new Themes().install(new Scene(page, 760, 520)));
      window.show();
      return window;
    });
    Fx.save(Fx.snapshot(page), "s3-accounts");
    run(() -> {
      ((javafx.scene.control.TextField) page.lookup("#s3-name")).setText("Lavoro");
      stage.close();
      page.close();
    });
    assertEquals(List.of("Lavoro"), accounts.all().stream().map(Account::name).toList());
  }

  @Test
  void editsWhoCanUseFiles() throws Exception {
    try (var s3 = new FakeS3()) {
      s3.bucket("dati");
      s3.put("dati", "foto/mare.jpg", "onde");
      s3.put("dati", "leggimi.txt", "ciao");
      var themes = new Themes();
      var confirmed = new java.util.ArrayList<String>();
      Dialogs dialogs = new Dialogs() {
        @Override
        public boolean confirm(Window owner, String question, String action) {
          confirmed.add(question);
          return true;
        }

        @Override
        public void showError(Window owner, String header, String details) {
          fail(header);
        }

        @Override
        public Scene style(Scene scene) {
          return themes.install(scene);
        }
      };
      AccessWindow.Clients clients = () -> new S3Client(s3.endpoint(), true,
          new Credentials(FakeS3.ACCESS_KEY, FakeS3.SECRET_KEY, ""), FakeS3.REGION,
          new java.util.concurrent.ConcurrentHashMap<>(), java.time.Clock.systemUTC());
      var folder = new app.tessilla.plugin.api.FileItem("foto", "/dati/foto", true, 0, java.time.Instant.EPOCH);
      var window = get(() -> new AccessWindow(null, List.of(folder), clients, dialogs));
      run(window::show);
      var root = get(() -> window.stage().getScene().getRoot());
      assertTrue(Fx.waitUntil(() -> get(() -> root.lookup("#s3-access-0-FULL_CONTROL")) != null, 10_000));
      var status = (javafx.scene.control.Label) get(() -> root.lookup("#s3-access-status"));
      // Make public, then apply.
      run(() -> ((javafx.scene.control.Button) root.lookupAll(".button").stream()
          .filter(node -> ((javafx.scene.control.Button) node).getText().equals("Rendi pubblico")).findFirst()
          .orElseThrow()).fire());
      Fx.waitUntil(() -> false, 300);
      Fx.save(Fx.snapshot(root), "s3-access");
      run(() -> ((javafx.scene.control.Button) root.lookupAll(".button").stream()
          .filter(node -> ((javafx.scene.control.Button) node).getText().equals("Applica")).findFirst()
          .orElseThrow()).fire());
      assertTrue(Fx.waitUntil(() -> get(status::getText).startsWith("Fatto"), 10_000), get(status::getText));
      assertEquals(1, confirmed.size(), "making a folder public is asked");
      assertTrue(s3.acl("dati", "foto/mare.jpg").contains("AllUsers"));
      assertFalse(s3.acl("dati", "leggimi.txt").contains("AllUsers"));
      run(() -> window.stage().close());

      s3.aclsOff.add("dati");
      var file = new app.tessilla.plugin.api.FileItem("leggimi.txt", "/dati/leggimi.txt", false, 4,
          java.time.Instant.EPOCH);
      var off = get(() -> new AccessWindow(null, List.of(file), clients, dialogs));
      run(off::show);
      var offRoot = get(() -> off.stage().getScene().getRoot());
      assertTrue(Fx.waitUntil(() -> get(() -> offRoot.lookup("#s3-access-0-FULL_CONTROL")) != null, 10_000));
      assertTrue(get(() -> offRoot.lookup("#s3-access-grid").isDisabled()));
      Fx.save(Fx.snapshot(offRoot), "s3-access-off");
      run(() -> off.stage().close());
    }
  }
}
