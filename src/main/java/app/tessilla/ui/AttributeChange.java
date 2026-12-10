package app.tessilla.ui;

import java.util.OptionalInt;

/**
 * Changes to the attributes of remote files.
 *
 * @param permissions new permissions, or empty to leave them as they are
 * @param owner       new owner, or an empty string
 * @param group       new group, or an empty string
 * @param contents    whether to also change what is inside the folders
 */
public record AttributeChange(OptionalInt permissions, String owner, String group, boolean contents) {
}
