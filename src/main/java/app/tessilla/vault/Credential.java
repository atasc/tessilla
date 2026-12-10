package app.tessilla.vault;

import java.util.UUID;

import static app.tessilla.i18n.Texts.tr;

/** A login that several hosts can share. */
public sealed interface Credential {

    UUID id();

    String name();

    String user();

    record PasswordCredential(UUID id, String name, String user, Secret password) implements Credential {

        public PasswordCredential {
            name = checkName(name);
            user = checkUser(user);
            if (password.isEmpty()) {
                throw new IllegalArgumentException(tr("credential.passwordMissing"));
            }
        }
    }

    /**
     * @param keyFile    path of the private key, which stays outside the vault
     * @param passphrase passphrase of the key, or an empty secret
     */
    record KeyCredential(UUID id, String name, String user, String keyFile, Secret passphrase)
            implements Credential {

        public KeyCredential {
            name = checkName(name);
            user = checkUser(user);
            keyFile = keyFile.strip();
            if (keyFile.isEmpty()) {
                throw new IllegalArgumentException(tr("credential.keyMissing"));
            }
        }
    }

    private static String checkName(String name) {
        if (name.isBlank()) {
            throw new IllegalArgumentException(tr("credential.nameMissing"));
        }
        return name.strip();
    }

    private static String checkUser(String user) {
        var text = user.strip();
        if (text.isEmpty() || text.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            throw new IllegalArgumentException(tr("credential.invalidUser"));
        }
        return text;
    }
}
