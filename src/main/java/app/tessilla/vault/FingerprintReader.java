package app.tessilla.vault;

/**
 * A fingerprint reader of this computer, with the fingers of the user who runs Tessilla.
 */
public interface FingerprintReader {

  enum Result {
    /**
     * A finger of the user.
     */
    MATCH,
    /**
     * A finger that is not one of the user's.
     */
    NO_MATCH,
    /**
     * No reader, no finger enrolled, a busy reader or another problem.
     */
    UNAVAILABLE
  }

  /**
   * Whether there is a reader with at least one finger of the user. Slow: never on the JavaFX thread.
   */
  boolean ready();

  /**
   * Waits until a finger is on the reader. It may wait for a long time; interrupting the thread
   * stops it and frees the reader.
   */
  Result verify() throws InterruptedException;
}
