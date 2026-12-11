package app.tessilla.s3;

import app.tessilla.plugin.api.Dialogs;
import app.tessilla.plugin.api.FileConnection;
import app.tessilla.plugin.api.FileItem;
import app.tessilla.plugin.api.FileStore;

import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import javafx.stage.Window;

/**
 * The buckets of an account, in a tab of Tessilla.
 */
final class S3Store implements FileStore {

  /**
   * The start of the keys of the saved tabs.
   */
  static final String KEY_PREFIX = "s3:";

  private final Account account;
  private final AwsProfiles profiles;
  /**
   * Shared by the connections, so that each learns the region of a bucket once.
   */
  private final ConcurrentMap<String, String> regions = new ConcurrentHashMap<>();

  /**
   * For the windows of the store, or null if it has none.
   */
  private final Dialogs dialogs;

  S3Store(Account account, AwsProfiles profiles) {
    this(account, profiles, null);
  }

  S3Store(Account account, AwsProfiles profiles, Dialogs dialogs) {
    this.account = account;
    this.profiles = profiles;
    this.dialogs = dialogs;
  }

  @Override
  public boolean editsAccess() {
    return dialogs != null;
  }

  @Override
  public void editAccess(Window owner, List<FileItem> items) {
    if (dialogs != null && !items.isEmpty()) {
      new AccessWindow(owner, items, this::client, dialogs).show();
    }
  }

  @Override
  public FileConnection open() throws IOException {
    return new S3Connection(client(), account);
  }

  /**
   * A client with the keys and the region of the account, read again each time from the profile.
   */
  S3Client client() throws IOException {
    Credentials credentials;
    String region = account.region();
    if (account.profile().isEmpty()) {
      credentials = new Credentials(account.accessKey(), account.secretKey(), "");
    } else {
      credentials = profiles.credentials(account.profile());
      if (region.isEmpty()) {
        region = profiles.region(account.profile()).orElse("");
      }
    }
    return new S3Client(account.endpoint(), account.pathStyle(), credentials,
        region.isEmpty() ? Account.DEFAULT_REGION : region, regions, Clock.systemUTC());
  }

  @Override
  public java.time.Duration longestLink() {
    return S3Client.LONGEST_LINK;
  }

  @Override
  public String title() {
    return account.label();
  }

  @Override
  public String key() {
    return KEY_PREFIX + account.id();
  }

  @Override
  public String id() {
    return KEY_PREFIX + account.id();
  }
}
