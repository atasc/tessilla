package app.tessera.importing;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;

/**
 * Decrypts the vault of Tabby: AES-256-CBC, with a key derived by PBKDF2. That format cannot detect
 * changes, so its contents are checked like any other data that is not trusted.
 */
final class TabbyVault {

    private static final int ITERATIONS = 100_000;
    private static final int KEY_BITS = 256;
    private static final int SUPPORTED_VERSION = 1;

    private TabbyVault() {
    }

    /** Returns the decrypted contents. The errors never include them. */
    static Map<?, ?> decrypt(Map<?, ?> stored, String passphrase) throws IOException {
        if (!(stored.get("version") instanceof Number version) || version.intValue() != SUPPORTED_VERSION) {
            throw new IOException("Versione del vault di Tabby non supportata");
        }
        byte[] plain;
        try {
            var salt = HexFormat.of().parseHex(text(stored, "keySalt"));
            var iv = HexFormat.of().parseHex(text(stored, "iv"));
            var contents = Base64.getDecoder().decode(text(stored, "contents"));
            var cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(passphrase, salt), new IvParameterSpec(iv));
            plain = cipher.doFinal(contents);
        } catch (GeneralSecurityException | IllegalArgumentException _) {
            throw wrong();
        }
        try {
            // A wrong passphrase can also produce random data, so parsing it can fail too.
            return JsonMapper.shared().readValue(plain, Map.class);
        } catch (JacksonException _) {
            throw wrong();
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private static SecretKeySpec deriveKey(String passphrase, byte[] salt) throws GeneralSecurityException {
        var spec = new PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, KEY_BITS);
        try {
            var key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).getEncoded();
            try {
                return new SecretKeySpec(key, "AES");
            } finally {
                Arrays.fill(key, (byte) 0);
            }
        } finally {
            spec.clearPassword();
        }
    }

    private static String text(Map<?, ?> values, String name) {
        if (values.get(name) instanceof String text) {
            return text;
        }
        throw new IllegalArgumentException("Missing value");
    }

    private static IOException wrong() {
        return new IOException("Passphrase errata, oppure il vault di Tabby è danneggiato");
    }
}
