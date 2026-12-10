package app.tessilla.files;

import java.time.Instant;

/**
 * What local and remote files have in common.
 */
public interface FileEntry {

  String name();

  /**
   * Whether it can be opened as a folder, also through a link.
   */
  boolean folder();

  boolean link();

  /**
   * Whether its contents can be read, also through a link.
   */
  boolean regular();

  long size();

  Instant modified();

  /**
   * Unix permissions, without the special bits.
   */
  int permissions();

  /**
   * Name or number of the owner, or an empty string if it is not known.
   */
  String owner();

  /**
   * The name without characters that could disguise it, only for showing it.
   */
  default String label() {
    return RemoteFile.visible(name());
  }
}
