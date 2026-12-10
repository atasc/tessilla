package app.tessilla.terminal;

import app.tessilla.vault.Secret;

import java.util.Objects;

/**
 * The saved password of a user, which a terminal offers to type when sudo asks for it.
 *
 * @param user the user who logged in: sudo asks for the password of the user who runs it
 */
public record SudoPassword(String user, Secret password) {

    public SudoPassword {
        Objects.requireNonNull(user);
        Objects.requireNonNull(password);
    }
}
