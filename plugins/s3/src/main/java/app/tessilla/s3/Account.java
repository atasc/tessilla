package app.tessilla.s3;

import java.net.URI;
import java.util.Locale;
import java.util.UUID;

import static app.tessilla.s3.Strings.tr;

/**
 * Where a bucket is and how to reach it.
 *
 * @param id        never changes: the saved tabs name the account with it
 * @param endpoint  address of a service compatible with S3, or an empty string for Amazon S3
 * @param region    region of the requests, or an empty string for the one of the profile, or us-east-1
 * @param profile   profile of the files of the AWS CLI whose keys are used, or an empty string to use
 *                  the keys written here
 * @param bucket    bucket, possibly with a folder, shown first; an empty string shows all the buckets
 * @param pathStyle whether the bucket goes in the path of the address instead of in the name of the host,
 *                  as most services other than Amazon S3 want
 */
record Account(String id, String name, String endpoint, String region, String profile, String accessKey,
               String secretKey, String bucket, boolean pathStyle) {

  static final String DEFAULT_REGION = "us-east-1";

  Account {
    id = id == null || id.isBlank() ? UUID.randomUUID().toString() : id;
    name = clean(name);
    endpoint = clean(endpoint);
    region = clean(region);
    profile = clean(profile);
    accessKey = clean(accessKey);
    secretKey = secretKey == null ? "" : secretKey;
    bucket = clean(bucket).replaceAll("^/+|/+$", "");
  }

  /**
   * A new account, with the usual settings of Amazon S3.
   */
  static Account create(String name) {
    return new Account("", name, "", "", "default", "", "", "", false);
  }

  /**
   * What the user sees: the name, or where the files are.
   */
  String label() {
    if (!name.isEmpty()) {
      return name;
    }
    var place = endpoint.isEmpty() ? "Amazon S3" : URI.create(endpoint).getHost();
    return bucket.isEmpty() ? place : place + " · " + bucket;
  }

  /**
   * Checks what the user typed, and returns a message for the first problem, or an empty string.
   */
  String problem() {
    if (!endpoint.isEmpty()) {
      try {
        var address = URI.create(endpoint);
        var scheme = address.getScheme() == null ? "" : address.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http") || address.getHost() == null) {
          return tr("account.badEndpoint");
        }
      } catch (IllegalArgumentException _) {
        return tr("account.badEndpoint");
      }
    }
    if (!region.isEmpty() && !region.matches("[a-z0-9-]+")) {
      return tr("account.badRegion");
    }
    if (profile.isEmpty() && (accessKey.isEmpty() || secretKey.isEmpty())) {
      return tr("account.noKeys");
    }
    return "";
  }

  private static String clean(String text) {
    return text == null ? "" : text.strip();
  }

  @Override
  public String toString() {
    // Never the secret, also in the logs.
    return "Account[" + id + ", " + label() + "]";
  }
}
