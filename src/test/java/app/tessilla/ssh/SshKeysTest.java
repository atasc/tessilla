package app.tessilla.ssh;

import app.tessilla.vault.Secret;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SshKeysTest {

    @TempDir
    Path directory;

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void makesKeysThatOpenSshReads() throws Exception {
        var file = directory.resolve("keys/id_ed25519");
        var line = SshKeys.generate(file, new Secret("una frase lunga"), "anna@pc");

        assertTrue(line.startsWith("ssh-ed25519 "), line);
        assertTrue(line.endsWith(" anna@pc"), line);
        assertEquals(line + "\n", Files.readString(directory.resolve("keys/id_ed25519.pub")));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        assertEquals("rwx------",
                PosixFilePermissions.toString(Files.getPosixFilePermissions(directory.resolve("keys"))));
        assertTrue(Files.readString(file).startsWith("-----BEGIN OPENSSH PRIVATE KEY-----\n"));

        // The public key is the one of the private key: ssh-keygen derives it with the passphrase.
        var derived = sshKeygen("-y", "-P", "una frase lunga", "-f", file.toString());
        if (derived != null) {
            assertEquals(line.substring(0, line.lastIndexOf(' ')), derived.strip().split(" ", 3)[0] + " "
                    + derived.strip().split(" ", 3)[1]);
            assertEquals(null, sshKeygen("-y", "-P", "sbagliata", "-f", file.toString()),
                    "the private key must be encrypted");
        }

        assertEquals(line, SshKeys.publicKey(file, new Secret("")), "read from the .pub file");
        Files.delete(directory.resolve("keys/id_ed25519.pub"));
        assertTrue(line.startsWith(SshKeys.publicKey(file, new Secret("una frase lunga"))),
                "derived from the private key");
        assertThrows(IOException.class, () -> SshKeys.publicKey(file, new Secret("sbagliata")));
    }

    @Test
    void makesKeysWithoutPassphrase() throws Exception {
        var file = directory.resolve("id_ed25519");
        var line = SshKeys.generate(file, new Secret(""), "");

        assertEquals(2, line.split(" ").length, line);
        Files.delete(directory.resolve("id_ed25519.pub"));
        assertEquals(line, SshKeys.publicKey(file, new Secret("")));
        var derived = sshKeygen("-y", "-P", "", "-f", file.toString());
        if (derived != null) {
            assertEquals(line, derived.strip());
        }
    }

    @Test
    void neverReplacesAKey() throws Exception {
        var file = directory.resolve("id_ed25519");
        Files.writeString(directory.resolve("id_ed25519.pub"), "vecchia");

        assertThrows(FileAlreadyExistsException.class, () -> SshKeys.generate(file, new Secret(""), ""));
        assertFalse(Files.exists(file));
        assertEquals("vecchia", Files.readString(directory.resolve("id_ed25519.pub")));

        Files.delete(directory.resolve("id_ed25519.pub"));
        Files.writeString(file, "vecchia");
        assertThrows(FileAlreadyExistsException.class, () -> SshKeys.generate(file, new Secret(""), ""));
        assertEquals("vecchia", Files.readString(file));
        assertFalse(Files.exists(directory.resolve("id_ed25519.pub")));
    }

    @Test
    void suggestsAFreeName() throws Exception {
        assertEquals("~/.ssh/id_ed25519", SshKeys.suggestedFile(directory));
        Files.createDirectories(directory.resolve(".ssh"));
        Files.writeString(directory.resolve(".ssh/id_ed25519"), "");
        assertEquals("~/.ssh/id_ed25519_2", SshKeys.suggestedFile(directory));
        Files.writeString(directory.resolve(".ssh/id_ed25519_2.pub"), "");
        assertEquals("~/.ssh/id_ed25519_3", SshKeys.suggestedFile(directory));
    }

    @Test
    void readsTheFileAsWritten() {
        assertEquals(Path.of(System.getProperty("user.home"), ".ssh/k"), SshKeys.file(" ~/.ssh/k "));
        assertEquals(Path.of("/etc/k"), SshKeys.file("/etc/k"));
        assertThrows(IllegalArgumentException.class, () -> SshKeys.file("k"));
        assertThrows(IllegalArgumentException.class, () -> SshKeys.file(" "));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void addsTheKeyOnceAndKeepsTheOthers() throws Exception {
        var home = Files.createDirectory(directory.resolve("home"));
        SshKeys.Commands shell = (command, input) -> runLocally(home, command, input);

        assertTrue(SshKeys.install(shell, "ssh-ed25519 AAAAuno anna@pc"));
        var keys = home.resolve(".ssh/authorized_keys");
        assertEquals("ssh-ed25519 AAAAuno anna@pc\n", Files.readString(keys));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(keys)));
        assertEquals("rwx------",
                PosixFilePermissions.toString(Files.getPosixFilePermissions(home.resolve(".ssh"))));

        assertFalse(SshKeys.install(shell, "ssh-ed25519 AAAAuno anna@pc\n"), "already there");
        assertEquals("ssh-ed25519 AAAAuno anna@pc\n", Files.readString(keys));

        // A file without the last newline must not glue two keys together.
        Files.writeString(keys, "ssh-rsa AAAAvecchia");
        assertTrue(SshKeys.install(shell, "ssh-ed25519 AAAAuno anna@pc"));
        assertEquals(List.of("ssh-rsa AAAAvecchia", "ssh-ed25519 AAAAuno anna@pc"),
                Files.readAllLines(keys));
        // Characters that the shell would interpret stay as they are.
        assertTrue(SshKeys.install(shell, "ssh-ed25519 AAAAdue $HOME `id` \"x\" * \\"));
        assertEquals("ssh-ed25519 AAAAdue $HOME `id` \"x\" * \\", Files.readAllLines(keys).getLast());

        assertThrows(IllegalArgumentException.class, () -> SshKeys.install(shell, "uno\ndue"));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void reportsWhatTheServerSays() throws Exception {
        var home = Files.createDirectory(directory.resolve("home"));
        Files.writeString(home.resolve(".ssh"), "not a folder");
        var problem = assertThrows(SshFailure.class,
                () -> SshKeys.install((command, input) -> runLocally(home, command, input), "ssh-ed25519 AAAA"));
        assertTrue(problem.getMessage().contains(".ssh"), problem.getMessage());
    }

    /** Runs the command as the server would, with a login shell that receives it as one string. */
    private static SshSession.Result runLocally(Path home, String command, String input) throws IOException {
        var process = new ProcessBuilder("sh", "-c", command).directory(home.toFile());
        process.environment().put("HOME", home.toString());
        var started = process.start();
        try (var stdin = started.getOutputStream()) {
            stdin.write(input.getBytes(UTF_8));
        }
        try {
            assertTrue(started.waitFor(20, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new IOException(e);
        }
        return new SshSession.Result(new String(started.getInputStream().readAllBytes(), UTF_8),
                new String(started.getErrorStream().readAllBytes(), UTF_8),
                OptionalInt.of(started.exitValue()), false, false);
    }

    /** What ssh-keygen writes, or null if it fails or is not installed. */
    private static String sshKeygen(String... arguments) throws Exception {
        var command = new java.util.ArrayList<>(List.of("ssh-keygen"));
        command.addAll(List.of(arguments));
        Process process;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(false).start();
        } catch (IOException _) {
            return null;
        }
        process.getOutputStream().close();
        assertTrue(process.waitFor(20, TimeUnit.SECONDS));
        var output = new String(process.getInputStream().readAllBytes(), UTF_8);
        return process.exitValue() == 0 ? output : null;
    }
}
