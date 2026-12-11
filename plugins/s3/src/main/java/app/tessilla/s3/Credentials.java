package app.tessilla.s3;

/**
 * The keys that sign the requests.
 *
 * @param sessionToken for temporary keys, or an empty string
 */
record Credentials(String accessKey, String secretKey, String sessionToken) {

  Credentials {
    if (accessKey == null || accessKey.isBlank() || secretKey == null || secretKey.isEmpty()) {
      throw new IllegalArgumentException(Strings.tr("account.noKeys"));
    }
    accessKey = accessKey.strip();
    sessionToken = sessionToken == null ? "" : sessionToken.strip();
  }

  @Override
  public String toString() {
    // Never the secrets, also in the logs.
    return "Credentials[" + accessKey + "]";
  }
}
