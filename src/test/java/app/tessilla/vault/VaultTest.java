package app.tessilla.vault;

import app.tessilla.vault.Credential.KeyCredential;
import app.tessilla.vault.Credential.PasswordCredential;
import app.tessilla.vault.Vault.State;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VaultTest {

    private static final String PASSWORD = "password-principale";
    private static final String SECRET = "SEGRETO-di-prova-àè";

    private final PasswordCredential login =
            new PasswordCredential(UUID.randomUUID(), "web", "anna", new Secret(SECRET));
    private final KeyCredential key = new KeyCredential(
            UUID.randomUUID(), "Chiave", "root", "~/.ssh/chiave", new Secret(SECRET + "-passphrase"));

    @TempDir
    Path directory;

    private Path file;
    private Vault vault;

    @BeforeEach
    void setUp() {
        file = directory.resolve("data/tessilla/vault.json");
        vault = TestVaults.at(file);
    }

    /** Test vector for Argon2id in RFC 9106, section 5.3. */
    @Test
    void argon2idMatchesTheStandard() {
        var generator = new Argon2BytesGenerator();
        generator.init(new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(32).withIterations(3).withParallelism(4)
                .withSalt(repeat(2, 16)).withSecret(repeat(3, 8)).withAdditional(repeat(4, 12)).build());
        var result = new byte[32];
        generator.generateBytes(repeat(1, 32), result);
        assertEquals("0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659",
                HexFormat.of().formatHex(result));
    }

    @Test
    void defaultParametersWork() throws Exception {
        var real = new Vault(file);
        real.create(PASSWORD);
        real.lock();
        real.unlock(PASSWORD);
        assertEquals(State.UNLOCKED, real.state());
        var kdf = json().get("kdf");
        assertEquals(256 * 1024, kdf.get("memoryKib").asInt());
        assertEquals(3, kdf.get("iterations").asInt());
    }

    @Test
    void storesEncryptedCredentialsAndReopensThem() throws Exception {
        assertEquals(State.MISSING, vault.state());
        assertEquals(Optional.empty(), vault.credentials());
        var changes = new AtomicInteger();
        var subscription = vault.onChange(changes::incrementAndGet);
        vault.create(PASSWORD);
        vault.save(login);
        vault.save(key);
        assertEquals(List.of(key, login), vault.credentials().orElseThrow());
        vault.lock();
        vault.lock();
        assertEquals(4, changes.get());
        subscription.close();
        assertEquals(State.LOCKED, vault.state());
        assertEquals(Optional.empty(), vault.credentials());
        assertThrows(VaultException.class, () -> vault.save(login));

        var text = Files.readString(file);
        for (var hidden : List.of(SECRET, "anna", "root", "web", "Chiave", ".ssh", PASSWORD)) {
            assertFalse(text.contains(hidden), hidden);
            assertFalse(text.contains(Base64.getEncoder().withoutPadding().encodeToString(hidden.getBytes(UTF_8))));
        }
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.getParent())));

        var reopened = TestVaults.at(file);
        assertThrows(VaultException.class, () -> reopened.unlock("password-sbagliata"));
        assertEquals(State.LOCKED, reopened.state());
        reopened.unlock(PASSWORD);
        assertEquals(List.of(key, login), reopened.credentials().orElseThrow());
        reopened.delete(key.id());
        reopened.save(new PasswordCredential(login.id(), "archivio", "marco", new Secret("nuova")));
        assertEquals("archivio", reopened.credentials().orElseThrow().getFirst().name());
        assertEquals(1, reopened.credentials().orElseThrow().size());
        assertEquals(4, changes.get(), "a closed subscription must stay silent");
    }

    @Test
    void neverReusesANonceAndAcceptsEquivalentCharacters() throws Exception {
        vault.create("caffè-perfetto");
        var nonces = new HashSet<String>();
        for (int i = 0; i < 50; i++) {
            nonces.add(json().get("nonce").asString());
            vault.save(login);
        }
        assertEquals(50, nonces.size());
        vault.lock();
        vault.unlock("caffè-perfetto");
        assertEquals(State.UNLOCKED, vault.state());
    }

    @Test
    void changingThePasswordReplacesSaltAndKey() throws Exception {
        vault.create(PASSWORD);
        vault.save(login);
        var salt = json().get("salt").asString();
        var before = Files.readAllBytes(file);
        assertThrows(VaultException.class, () -> vault.changePassword("sbagliata!!", "nuova-password"));
        assertThrows(IllegalArgumentException.class, () -> vault.changePassword(PASSWORD, "corta"));
        assertArrayEquals(before, Files.readAllBytes(file));

        vault.changePassword(PASSWORD, "nuova-password");
        assertNotEquals(salt, json().get("salt").asString());
        vault.save(key);
        vault.lock();
        assertThrows(VaultException.class, () -> vault.unlock(PASSWORD));
        vault.unlock("nuova-password");
        assertEquals(List.of(key, login), vault.credentials().orElseThrow());
    }

    @Test
    void everyChangeToTheFileIsDetected() throws Exception {
        vault.create(PASSWORD);
        vault.save(login);
        vault.lock();
        var original = Files.readString(file);
        for (var field : List.of("salt", "nonce", "data")) {
            var json = json();
            var bytes = Base64.getDecoder().decode(json.get(field).asString());
            for (int position : new int[]{0, bytes.length / 2, bytes.length - 1}) {
                var changed = bytes.clone();
                changed[position] ^= 1;
                json.put(field, Base64.getEncoder().encodeToString(changed));
                assertUnreadable(json.toString());
            }
        }
        for (var parameter : List.of("memoryKib", "iterations", "parallelism")) {
            var json = json(original);
            var kdf = (ObjectNode) json.get("kdf");
            kdf.put(parameter, kdf.get(parameter).asInt() + 1);
            assertUnreadable(json.toString());
        }
        for (int length = 0; length < original.length(); length += 25) {
            assertUnreadable(original.substring(0, length));
        }
        Files.writeString(file, original);
        vault.unlock(PASSWORD);
        assertEquals(List.of(login), vault.credentials().orElseThrow());
    }

    /** These values must be refused before any memory is allocated. */
    @ParameterizedTest
    @ValueSource(strings = {
            "memoryKib:2147483647", "memoryKib:524289", "memoryKib:8", "memoryKib:-1", "iterations:1",
            "iterations:11", "parallelism:0", "parallelism:5"})
    void refusesParametersOutOfRange(String change) throws Exception {
        vault.create(PASSWORD);
        vault.lock();
        var json = json();
        ((ObjectNode) json.get("kdf")).put(change.split(":")[0], Integer.parseInt(change.split(":")[1]));
        Files.writeString(file, json.toString());
        assertTrue(assertThrows(VaultException.class, () -> vault.unlock(PASSWORD))
                .getMessage().contains("parametri non validi"));
    }

    @Test
    void refusesUnknownVersionsFieldsAndHugeFiles() throws Exception {
        vault.create(PASSWORD);
        vault.lock();
        var original = Files.readString(file);
        assertUnreadable(json().put("version", 2).toString());
        assertUnreadable(json(original).put("futuro", true).toString());
        assertUnreadable(original + "{}");
        assertUnreadable("null");
        assertUnreadable("{}");
        assertUnreadable(" ".repeat(16 * 1024 * 1024 + 1));
    }

    @Test
    void failedSavesAndForeignChangesLoseNothing() throws Exception {
        vault.create(PASSWORD);
        vault.save(login);
        assertThrows(VaultException.class, () -> TestVaults.at(file).create(PASSWORD));

        var other = TestVaults.at(file);
        other.unlock(PASSWORD);
        other.save(key);
        assertTrue(assertThrows(VaultException.class, () -> vault.delete(login.id()))
                .getMessage().contains("è cambiato"));
        assertEquals(List.of(login), vault.credentials().orElseThrow());
        vault.lock();
        vault.unlock(PASSWORD);
        assertEquals(List.of(key, login), vault.credentials().orElseThrow());

        var before = Files.readAllBytes(file);
        Files.setPosixFilePermissions(file.getParent(), PosixFilePermissions.fromString("r-x------"));
        try {
            assertThrows(IOException.class, () -> vault.delete(login.id()));
            assertThrows(IOException.class, () -> vault.changePassword(PASSWORD, "nuova-password"));
        } finally {
            Files.setPosixFilePermissions(file.getParent(), PosixFilePermissions.fromString("rwx------"));
        }
        assertArrayEquals(before, Files.readAllBytes(file));
        assertEquals(List.of(key, login), vault.credentials().orElseThrow());
        vault.save(login);
        try (var files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList(), "temporary files left behind");
        }
        vault.lock();
        vault.unlock(PASSWORD);

        Files.delete(file);
        assertThrows(VaultException.class, () -> vault.save(login));
        assertFalse(Files.exists(file));
    }

    /** Encrypted data that decrypts correctly but is not valid must not be quoted in the error. */
    @Test
    void neverShowsSecretsInTextOrErrors() throws Exception {
        assertFalse((login + " " + key + " " + new Secret(SECRET)).contains("SEGRETO"));
        assertEquals(new Secret(SECRET).hashCode(), new Secret("altro").hashCode());

        var kdf = new KdfParameters(19 * 1024, 2, 1);
        var salt = VaultFile.newSalt();
        var derived = kdf.deriveKey(PASSWORD, salt);
        var sealed = VaultFile.encrypt(List.of(login), derived, kdf, salt);
        assertEquals(List.of(login), sealed.decrypt(derived));
        for (var invalid : List.of(SECRET, "[{\"type\":\"" + SECRET + "\"}]", "[{\"" + SECRET + "\":1}]", "[null]",
                "[{\"type\":\"PASSWORD\",\"secret\":\"" + SECRET + "\"}]")) {
            var error = assertThrows(VaultException.class,
                    () -> sealWith(invalid, derived, kdf, salt).decrypt(derived));
            var trace = new StringWriter();
            error.printStackTrace(new PrintWriter(trace));
            assertFalse(trace.toString().contains("SEGRETO"), trace.toString());
        }
    }

    @Test
    void checksNewPasswordsAndCredentials() {
        assertThrows(IllegalArgumentException.class, () -> vault.create("123456789"));
        assertFalse(Files.exists(file));
        var id = UUID.randomUUID();
        var secret = new Secret("x");
        assertThrows(IllegalArgumentException.class, () -> new PasswordCredential(id, " ", "anna", secret));
        assertThrows(IllegalArgumentException.class, () -> new PasswordCredential(id, "a", "a b", secret));
        assertThrows(IllegalArgumentException.class, () -> new PasswordCredential(id, "a", "anna", new Secret("")));
        assertThrows(IllegalArgumentException.class, () -> new KeyCredential(id, "a", "anna", " ", secret));
    }

    private void assertUnreadable(String contents) throws IOException {
        Files.writeString(file, contents);
        assertThrows(VaultException.class, () -> vault.unlock(PASSWORD));
        assertEquals(State.LOCKED, vault.state());
        assertEquals(contents, Files.readString(file), "the file must not be changed");
    }

    private ObjectNode json() throws IOException {
        return json(Files.readString(file));
    }

    private static ObjectNode json(String text) {
        return (ObjectNode) JsonMapper.shared().readTree(text);
    }

    /** Encrypts any text, using the same header as a real vault. */
    private static VaultFile sealWith(String text, byte[] key, KdfParameters kdf, byte[] salt) throws Exception {
        var nonce = new byte[12];
        new java.security.SecureRandom().nextBytes(nonce);
        var cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec(key, "AES"),
                new javax.crypto.spec.GCMParameterSpec(128, nonce));
        cipher.updateAAD(java.nio.ByteBuffer.allocate(13 + 16 + salt.length).put("Tessera vault".getBytes(UTF_8))
                .putInt(1).putInt(kdf.memoryKib()).putInt(kdf.iterations()).putInt(kdf.parallelism())
                .put(salt).array());
        return new VaultFile(1, kdf, salt, nonce, cipher.doFinal(text.getBytes(UTF_8)));
    }

    private static byte[] repeat(int value, int length) {
        var bytes = new byte[length];
        Arrays.fill(bytes, (byte) value);
        return bytes;
    }
}
