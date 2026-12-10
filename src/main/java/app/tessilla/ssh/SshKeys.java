package app.tessilla.ssh;

import app.tessilla.storage.UserDirectories;
import app.tessilla.vault.Secret;
import org.apache.sshd.common.NamedResource;
import org.apache.sshd.common.config.keys.FilePasswordProvider;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyEncryptionContext;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter;
import org.apache.sshd.common.util.security.SecurityUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.time.Duration;
import java.util.Set;

import static app.tessilla.i18n.Texts.tr;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Makes key pairs, as ssh-keygen does, and adds a public key to the keys that a server accepts. */
public final class SshKeys {

    /**
     * Adds the line it reads to ~/.ssh/authorized_keys, unless it is already there, and says which.
     * Folder and file get the permissions that the server wants; SELinux wants its label too. No single
     * quote, because the script is sent inside single quotes.
     */
    static final String INSTALL = """
            umask 077
            d="$HOME/.ssh"; f="$d/authorized_keys"
            mkdir -p "$d" && chmod 700 "$d" && touch "$f" && chmod 600 "$f" || exit 1
            IFS= read -r k || [ -n "$k" ] || exit 2
            if grep -qxF -- "$k" "$f"; then echo present; exit 0; fi
            if [ -s "$f" ] && [ -n "$(tail -c 1 "$f")" ]; then echo >> "$f"; fi
            printf "%s\\n" "$k" >> "$f" || exit 1
            command -v restorecon >/dev/null 2>&1 && restorecon -R "$d" >/dev/null 2>&1
            echo added
            """;

    private static final Duration INSTALL_TIMEOUT = Duration.ofSeconds(30);

    /** Runs a command on the server, with what it reads. */
    @FunctionalInterface
    public interface Commands {
        SshSession.Result run(String command, String input) throws IOException;
    }

    private SshKeys() {
    }

    /** The file of a key as the user wrote it, with {@code ~} for their home. */
    public static Path file(String text) {
        try {
            var path = Path.of(UserDirectories.expandTilde(text.strip()));
            if (text.isBlank() || !path.isAbsolute()) {
                throw new IllegalArgumentException(tr("sshKeys.pathNotAbsolute"));
            }
            return path;
        } catch (InvalidPathException _) {
            throw new IllegalArgumentException(tr("sshKeys.pathNotAbsolute"));
        }
    }

    /** The first of id_ed25519, id_ed25519_2, … that is free in the usual folder of the keys. */
    public static String suggestedFile(Path home) {
        var folder = home.resolve(".ssh");
        for (int number = 1; ; number++) {
            var name = number == 1 ? "id_ed25519" : "id_ed25519_" + number;
            if (!Files.exists(folder.resolve(name)) && !Files.exists(folder.resolve(name + ".pub"))) {
                return "~/.ssh/" + name;
            }
        }
    }

    /**
     * Makes an Ed25519 key, and writes it in the format of OpenSSH: the private key, readable only by
     * the user, and the public one beside it with {@code .pub} added. It replaces nothing.
     *
     * @param passphrase encrypts the private key; empty to leave it in clear
     * @return the line of the public key, as authorized_keys wants it
     */
    public static String generate(Path file, Secret passphrase, String comment) throws IOException {
        var publicFile = publicFile(file);
        for (var existing : new Path[] {file, publicFile}) {
            if (Files.exists(existing)) {
                throw new FileAlreadyExistsException(existing.toString(), null, tr("sshKeys.exists", existing));
            }
        }
        KeyPair pair;
        byte[] privateText;
        try {
            var generator = SecurityUtils.getKeyPairGenerator(SecurityUtils.EDDSA);
            generator.initialize(256);
            pair = generator.generateKeyPair();
            var options = new OpenSSHKeyEncryptionContext();
            options.setCipherType("256");
            if (!passphrase.isEmpty()) {
                options.setPassword(passphrase.reveal());
            }
            var bytes = new ByteArrayOutputStream();
            OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(pair, comment, options, bytes);
            privateText = bytes.toByteArray();
        } catch (GeneralSecurityException e) {
            throw new IOException(tr("sshKeys.failed", e.getMessage()), e);
        }
        var line = PublicKeyEntry.toString(pair.getPublic()) + (comment.isBlank() ? "" : " " + comment.strip());

        var folder = file.toAbsolutePath().getParent();
        if (!Files.isDirectory(folder)) {
            try {
                Files.createDirectories(folder, PosixFilePermissions.asFileAttribute(
                        PosixFilePermissions.fromString("rwx------")));
            } catch (UnsupportedOperationException _) {
                Files.createDirectories(folder);
            }
        }
        writeNew(file, privateText, "rw-------");
        try {
            writeNew(publicFile, (line + "\n").getBytes(UTF_8), "rw-r--r--");
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(file);
            throw e;
        }
        return line;
    }

    /**
     * The line of the public key of a private one: from the {@code .pub} file beside it, which keeps its
     * comment, or else from the private key itself.
     */
    public static String publicKey(Path file, Secret passphrase) throws IOException {
        var publicFile = publicFile(file);
        if (Files.isRegularFile(publicFile)) {
            var line = Files.readString(publicFile, UTF_8).lines().map(String::strip)
                    .filter(text -> !text.isEmpty() && !text.startsWith("#")).findFirst();
            if (line.isPresent()) {
                return oneLine(line.get());
            }
        }
        if (!Files.isRegularFile(file)) {
            throw new IOException(tr("sshKeys.missing", file));
        }
        try (var input = Files.newInputStream(file)) {
            var keys = SecurityUtils.loadKeyPairIdentities(null, NamedResource.ofName(file.toString()), input,
                    passphrase.isEmpty() ? FilePasswordProvider.EMPTY
                            : FilePasswordProvider.of(passphrase.reveal()));
            if (keys != null) {
                for (var pair : keys) {
                    return PublicKeyEntry.toString(pair.getPublic());
                }
            }
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            throw new IOException(tr("sshKeys.unreadable", file), e);
        }
        throw new IOException(tr("sshKeys.unreadable", file));
    }

    /**
     * Adds a public key to the keys that the user of the connection can log in with.
     *
     * @return false if the server had it already
     */
    public static boolean install(SshSession session, String publicKey) throws IOException {
        return install((command, input) -> session.run(command, input, INSTALL_TIMEOUT, 4096), publicKey);
    }

    static boolean install(Commands commands, String publicKey) throws IOException {
        var line = oneLine(publicKey);
        // The login shell of the user may not be a POSIX one.
        var result = commands.run("sh -c '" + INSTALL + "'", line + "\n");
        var answer = result.output().strip();
        if (result.status().orElse(-1) == 0 && (answer.equals("added") || answer.equals("present"))) {
            return answer.equals("added");
        }
        var reason = result.timedOut() ? tr("sshKeys.timedOut")
                : !result.errors().isBlank() ? result.errors().strip() : answer;
        throw new SshFailure(tr("sshKeys.installFailed", reason));
    }

    private static String oneLine(String key) {
        var line = key.strip();
        if (line.isEmpty() || line.chars().anyMatch(c -> c == '\n' || c == '\r' || c == 0)) {
            throw new IllegalArgumentException(tr("sshKeys.badPublicKey"));
        }
        return line;
    }

    private static Path publicFile(Path file) {
        return file.resolveSibling(file.getFileName() + ".pub");
    }

    private static void writeNew(Path file, byte[] content, String permissions) throws IOException {
        Set<java.nio.file.attribute.PosixFilePermission> wanted = PosixFilePermissions.fromString(permissions);
        try {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(wanted));
        } catch (UnsupportedOperationException _) {
            // Not a POSIX file system, as on Windows: the folder of the user is private already.
            Files.createFile(file);
        } catch (FileAlreadyExistsException e) {
            throw new FileAlreadyExistsException(file.toString(), null, tr("sshKeys.exists", file));
        }
        try {
            Files.write(file, content, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException e) {
            Files.deleteIfExists(file);
            throw e;
        }
    }
}
