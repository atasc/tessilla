package app.tessilla.testing;

import org.junit.jupiter.api.Assumptions;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** A temporary OpenSSH server on the loopback interface, with its own keys and files. */
public final class OpenSshServer implements AutoCloseable {

    private static final Path SSHD = Path.of("/usr/sbin/sshd");

    private final Process process;
    private final Path key;
    private final int port;

    public OpenSshServer(Path directory) throws Exception {
        this(directory, "");
    }

    /**
     * Skips the test if OpenSSH is not installed.
     *
     * @param options more lines for the configuration
     */
    public OpenSshServer(Path directory, String options) throws Exception {
        Assumptions.assumeTrue(Files.isExecutable(SSHD), "OpenSSH server not installed");
        var hostKey = keygen(directory.resolve("sshd-host"));
        key = keygen(directory.resolve("sshd-login"));
        try (var probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        var config = Files.writeString(directory.resolve("sshd_config"), """
                Port %d
                ListenAddress 127.0.0.1
                HostKey %s
                PidFile none
                AuthorizedKeysFile %s.pub
                StrictModes no
                UsePAM no
                PasswordAuthentication no
                KbdInteractiveAuthentication no
                Subsystem sftp internal-sftp
                # The shells are those of the real user, whose history must stay as it is.
                SetEnv HISTFILE=
                %s
                """.formatted(port, hostKey, key, options));
        process = new ProcessBuilder(SSHD.toString(), "-D", "-f", config.toString())
                .redirectErrorStream(true).redirectOutput(directory.resolve("sshd.log").toFile()).start();
        if (!Fx.waitUntil(this::accepts, 5_000)) {
            close();
            throw new IOException("sshd did not start");
        }
    }

    /** Private key that can log in as the current user. */
    public Path key() {
        return key;
    }

    public int port() {
        return port;
    }

    private boolean accepts() {
        try (var _ = new Socket(InetAddress.getLoopbackAddress(), port)) {
            return true;
        } catch (IOException _) {
            return false;
        }
    }

    private static Path keygen(Path file) throws Exception {
        var process = new ProcessBuilder("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", file.toString()).start();
        if (process.waitFor() != 0) {
            throw new IOException("ssh-keygen failed");
        }
        return file;
    }

    @Override
    public void close() throws InterruptedException {
        process.destroy();
        process.waitFor(5, TimeUnit.SECONDS);
    }
}
