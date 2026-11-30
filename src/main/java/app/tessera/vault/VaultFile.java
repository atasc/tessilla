package app.tessera.vault;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * The encrypted format. The credentials are encrypted with AES-256-GCM, which also protects the
 * header: changing any part of the file makes it unreadable.
 */
record VaultFile(int version, KdfParameters kdf, byte[] salt, byte[] nonce, byte[] data) {

    private static final int VERSION = 1;
    private static final int SALT_BYTES = 16;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final byte[] PURPOSE = "Tessera vault".getBytes(UTF_8);

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    private enum Type { PASSWORD, KEY }

    /** A credential in the encrypted data. Never log it: its text contains the secret. */
    private record Stored(Type type, UUID id, String name, String user, String keyFile, String secret) {

        private static Stored of(Credential credential) {
            return switch (credential) {
                case Credential.PasswordCredential(var id, var name, var user, var password) ->
                        new Stored(Type.PASSWORD, id, name, user, null, password.reveal());
                case Credential.KeyCredential(var id, var name, var user, var keyFile, var passphrase) ->
                        new Stored(Type.KEY, id, name, user, keyFile, passphrase.reveal());
            };
        }

        private Credential toCredential() {
            return switch (type) {
                case PASSWORD -> new Credential.PasswordCredential(id, name, user, new Secret(secret));
                case KEY -> new Credential.KeyCredential(id, name, user, keyFile, new Secret(secret));
            };
        }
    }

    static byte[] newSalt() {
        return random(SALT_BYTES);
    }

    /** Encrypts the credentials. Every call uses a new nonce. */
    static VaultFile encrypt(List<Credential> credentials, byte[] key, KdfParameters kdf, byte[] salt) {
        var plain = JSON.writeValueAsBytes(credentials.stream().map(Stored::of).toList());
        try {
            var nonce = random(NONCE_BYTES);
            var data = cipher(Cipher.ENCRYPT_MODE, key, nonce, header(VERSION, kdf, salt)).doFinal(plain);
            return new VaultFile(VERSION, kdf, salt, nonce, data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM is not available", e);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    static VaultFile parse(byte[] bytes) throws VaultException {
        VaultFile file;
        try {
            file = JSON.readValue(bytes, VaultFile.class);
        } catch (JacksonException | IllegalArgumentException _) {
            throw new VaultException("Il file del vault è danneggiato o ha parametri non validi");
        }
        if (file == null || file.version != VERSION) {
            throw new VaultException("Versione del vault non supportata");
        }
        if (file.kdf == null || file.salt == null || file.salt.length != SALT_BYTES
                || file.nonce == null || file.nonce.length != NONCE_BYTES
                || file.data == null || file.data.length < TAG_BITS / Byte.SIZE) {
            throw new VaultException("Il file del vault è danneggiato");
        }
        return file;
    }

    byte[] toBytes() {
        return JSON.writeValueAsBytes(this);
    }

    List<Credential> decrypt(byte[] key) throws VaultException {
        byte[] plain;
        try {
            plain = cipher(Cipher.DECRYPT_MODE, key, nonce, header(version, kdf, salt)).doFinal(data);
        } catch (AEADBadTagException _) {
            // The two cases cannot be told apart.
            throw new VaultException("Password errata, oppure il file del vault è stato alterato");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM is not available", e);
        }
        try {
            return Arrays.stream(JSON.readValue(plain, Stored[].class)).map(Stored::toCredential).toList();
        } catch (JacksonException | IllegalArgumentException | NullPointerException _) {
            // Never keep the cause: parser errors can quote the decrypted text.
            throw new VaultException("Il contenuto del vault non è valido");
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private static Cipher cipher(int mode, byte[] key, byte[] nonce, byte[] header) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(header);
        return cipher;
    }

    private static byte[] header(int version, KdfParameters kdf, byte[] salt) {
        return ByteBuffer.allocate(PURPOSE.length + 4 * Integer.BYTES + salt.length)
                .put(PURPOSE)
                .putInt(version)
                .putInt(kdf.memoryKib())
                .putInt(kdf.iterations())
                .putInt(kdf.parallelism())
                .put(salt)
                .array();
    }

    private static byte[] random(int length) {
        var bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
