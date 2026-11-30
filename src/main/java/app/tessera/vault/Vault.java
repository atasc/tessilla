package app.tessera.vault;

import app.tessera.storage.PrivateFile;
import app.tessera.storage.UserDirectories;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * Credentials encrypted with a master password, which cannot be recovered. It protects the file on
 * disk, not from other programs run by the same user while it is unlocked.
 *
 * <p>Thread-safe. Methods that take a password are slow on purpose: do not call them on the JavaFX
 * thread. The others never wait for them.
 */
public final class Vault {

    public static final int MIN_PASSWORD_LENGTH = 10;

    public enum State { MISSING, LOCKED, UNLOCKED }

    /** Stops the notifications. */
    @FunctionalInterface
    public interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    private static final long MAX_FILE_BYTES = 16L * 1024 * 1024;
    private static final Comparator<Credential> ORDER = Comparator
            .comparing(Credential::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(Credential::id);

    /** What is kept while unlocked. Not a record, so it has no text with its contents. */
    private static final class Session {

        private final byte[] key;
        private final KdfParameters kdf;
        private final byte[] salt;
        /** Contents of the file when it was last read or written. */
        private final byte[] file;
        private final List<Credential> credentials;

        private Session(byte[] key, KdfParameters kdf, byte[] salt, byte[] file, List<Credential> credentials) {
            this.key = key;
            this.kdf = kdf;
            this.salt = salt;
            this.file = file;
            this.credentials = credentials.stream().sorted(ORDER).toList();
        }
    }

    private final Path path;
    private final KdfParameters newVaultParameters;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    /** Null while locked. Changed only while holding the monitor. */
    private volatile Session session;

    public Vault(Path path) {
        this(path, KdfParameters.DEFAULT);
    }

    Vault(Path path, KdfParameters newVaultParameters) {
        this.path = path;
        this.newVaultParameters = newVaultParameters;
    }

    /** File in the user's data directory. */
    public static Path defaultFile() {
        return UserDirectories.data().resolve("vault.json");
    }

    public State state() {
        if (session != null) {
            return State.UNLOCKED;
        }
        return Files.exists(path) ? State.LOCKED : State.MISSING;
    }

    /** Calls {@code listener} after each change, on the thread that made it. */
    public Subscription onChange(Runnable listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    /** The credentials sorted by name, or empty while locked. */
    public Optional<List<Credential>> credentials() {
        return Optional.ofNullable(session).map(current -> current.credentials);
    }

    /** Creates an empty vault and leaves it unlocked. Never replaces an existing file. */
    public void create(String password) throws IOException {
        create(password, List.of());
    }

    private void create(String password, List<Credential> credentials) throws IOException {
        checkNewPassword(password);
        requireMissing();
        var salt = VaultFile.newSalt();
        var key = newVaultParameters.deriveKey(password, salt);
        synchronized (this) {
            requireMissing();
            session = write(key, newVaultParameters, salt, credentials);
        }
        notifyListeners();
    }

    public void unlock(String password) throws IOException {
        var bytes = read();
        var file = VaultFile.parse(bytes);
        var key = file.kdf().deriveKey(password, file.salt());
        Session opened;
        try {
            opened = new Session(key, file.kdf(), file.salt(), bytes, file.decrypt(key));
        } catch (VaultException e) {
            Arrays.fill(key, (byte) 0);
            throw e;
        }
        synchronized (this) {
            if (session != null) {
                Arrays.fill(key, (byte) 0);
                return;
            }
            session = opened;
        }
        notifyListeners();
    }

    /** Forgets the key and the credentials. The JVM may still hold copies of them for a while. */
    public void lock() {
        synchronized (this) {
            if (session == null) {
                return;
            }
            Arrays.fill(session.key, (byte) 0);
            session = null;
        }
        notifyListeners();
    }

    /**
     * Encrypts everything again with a new key. Copies of the old file can still be opened with the
     * old password.
     */
    public void changePassword(String current, String replacement) throws IOException {
        checkNewPassword(replacement);
        var before = requireUnlocked();
        var currentKey = before.kdf.deriveKey(current, before.salt);
        var salt = VaultFile.newSalt();
        var key = newVaultParameters.deriveKey(replacement, salt);
        try {
            synchronized (this) {
                var now = requireUnlocked();
                if (!Arrays.equals(now.salt, before.salt) || !MessageDigest.isEqual(now.key, currentKey)) {
                    throw new VaultException("La password attuale non è corretta");
                }
                session = write(key, newVaultParameters, salt, now.credentials);
                Arrays.fill(now.key, (byte) 0);
            }
        } finally {
            Arrays.fill(currentKey, (byte) 0);
        }
        notifyListeners();
    }

    /** Adds a credential, or replaces the one with the same ID. */
    public void save(Credential credential) throws IOException {
        replaceCredentials(Set.of(credential.id()), List.of(credential));
    }

    /** Adds several credentials in one step: either all of them are saved, or none. */
    public void addAll(List<Credential> credentials) throws IOException {
        replaceCredentials(Set.of(), credentials);
    }

    public void delete(UUID id) throws IOException {
        deleteAll(Set.of(id));
    }

    public void deleteAll(Set<UUID> ids) throws IOException {
        replaceCredentials(ids, List.of());
    }

    /** The encrypted file, if there is one. It can be opened only with its master password. */
    public Optional<byte[]> copy() throws IOException {
        if (state() == State.MISSING) {
            return Optional.empty();
        }
        var bytes = read();
        checkCopy(bytes);
        return Optional.of(bytes);
    }

    /** Fails if the format is not valid. Whether it can be decrypted is known only with the password. */
    public static void checkCopy(byte[] copy) throws IOException {
        VaultFile.parse(copy);
    }

    /**
     * Adds the credentials of a copy, which keep their IDs. If there is no vault, creates it with the
     * password of the copy; otherwise the vault must be unlocked, and its password does not change.
     *
     * @param password master password of the copy
     * @param replace  whether to replace the credentials with the same IDs, instead of keeping them
     * @return how many credentials were added or replaced
     */
    public int merge(byte[] copy, String password, boolean replace) throws IOException {
        boolean missing = state() == State.MISSING;
        if (!missing) {
            requireUnlocked();
        }
        var found = decrypt(copy, password);
        if (missing) {
            create(password, found);
            return found.size();
        }
        Set<UUID> kept = replace ? Set.of() : ids(requireUnlocked().credentials);
        var chosen = found.stream().filter(credential -> !kept.contains(credential.id())).toList();
        if (!chosen.isEmpty()) {
            replaceCredentials(ids(chosen), chosen);
        }
        return chosen.size();
    }

    private static List<Credential> decrypt(byte[] copy, String password) throws IOException {
        var file = VaultFile.parse(copy);
        var key = file.kdf().deriveKey(password, file.salt());
        try {
            return file.decrypt(key);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    private static Set<UUID> ids(List<Credential> credentials) {
        return credentials.stream().map(Credential::id).collect(Collectors.toSet());
    }

    private void replaceCredentials(Set<UUID> removed, List<Credential> added) throws IOException {
        synchronized (this) {
            var current = requireUnlocked();
            var changed = new ArrayList<>(current.credentials);
            changed.removeIf(credential -> removed.contains(credential.id()));
            changed.addAll(added);
            session = write(current.key, current.kdf, current.salt, changed);
        }
        notifyListeners();
    }

    /** Writes the file, unless another program changed it. If this fails, nothing changes. */
    private Session write(byte[] key, KdfParameters kdf, byte[] salt, List<Credential> credentials)
            throws IOException {
        if (session != null && (!Files.exists(path) || !Arrays.equals(read(), session.file))) {
            throw new VaultException("Il file del vault è cambiato, forse in un'altra finestra di Tessera. "
                    + "Blocca e sblocca il vault, poi riprova");
        }
        var bytes = VaultFile.encrypt(credentials, key, kdf, salt).toBytes();
        if (bytes.length > MAX_FILE_BYTES) {
            throw new VaultException("Il vault è troppo grande");
        }
        PrivateFile.replace(path, bytes);
        return new Session(key, kdf, salt, bytes, credentials);
    }

    private byte[] read() throws IOException {
        if (!Files.exists(path)) {
            throw new VaultException("Il vault non esiste");
        }
        if (Files.size(path) > MAX_FILE_BYTES) {
            throw new VaultException("Il file del vault è troppo grande");
        }
        return Files.readAllBytes(path);
    }

    private Session requireUnlocked() throws VaultException {
        var current = session;
        if (current == null) {
            throw new VaultException("Il vault è bloccato");
        }
        return current;
    }

    private void requireMissing() throws VaultException {
        if (state() != State.MISSING) {
            throw new VaultException("Il vault esiste già");
        }
    }

    private static void checkNewPassword(String password) {
        if (password.codePointCount(0, password.length()) < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException(
                    "La password principale deve avere almeno " + MIN_PASSWORD_LENGTH + " caratteri");
        }
    }

    private void notifyListeners() {
        listeners.forEach(Runnable::run);
    }
}
