package app.tessilla.s3;

import java.io.IOException;

import static app.tessilla.s3.Strings.tr;

/**
 * An answer of S3 that is an error. Its message is meant for the user.
 */
final class S3Exception extends IOException {

  private final int status;
  private final String code;

  S3Exception(int status, String code, String details, String subject) {
    super(explain(status, code, details, subject));
    this.status = status;
    this.code = code;
  }

  int status() {
    return status;
  }

  /**
   * The code of the error, like {@code NoSuchKey}, or an empty string if the answer had none.
   */
  String code() {
    return code;
  }

  private static String explain(int status, String code, String details, String subject) {
    return switch (code) {
      case "NoSuchBucket" -> tr("error.noBucket", subject);
      case "NoSuchKey" -> tr("error.noKey", subject);
      case "AccessDenied", "AllAccessDisabled" -> tr("error.denied", subject);
      case "InvalidAccessKeyId", "SignatureDoesNotMatch", "ExpiredToken", "InvalidToken" ->
          tr("error.credentials", code);
      case "BucketAlreadyExists", "BucketAlreadyOwnedByYou" -> tr("error.bucketExists", subject);
      case "BucketNotEmpty" -> tr("error.bucketNotEmpty", subject);
      case "InvalidBucketName" -> tr("error.bucketName", subject);
      case "RequestTimeTooSkewed" -> tr("error.clock");
      case "SlowDown", "ServiceUnavailable" -> tr("error.slowDown");
      case "EntityTooLarge" -> tr("error.tooLarge", subject);
      case "AccessControlListNotSupported" -> tr("error.aclsOff", subject);
      default -> {
        if (code.isEmpty()) {
          yield status == 404 ? tr("error.missing", subject)
              : status == 403 ? tr("error.denied", subject) : tr("error.status", status, subject);
        }
        yield details.isBlank() ? tr("error.code", code, subject) : tr("error.details", code, details);
      }
    };
  }
}
