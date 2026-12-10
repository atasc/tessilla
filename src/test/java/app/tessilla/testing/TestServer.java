package app.tessilla.testing;

import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.core.CoreModuleProperties;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ExitCallback;
import org.apache.sshd.server.Signal;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.forward.AcceptAllForwardingFilter;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * An SSH server on the loopback interface, with a tiny shell that reports its size and repeats each line.
 * The line {@code sudo} asks for a password as sudo does, and shows the answer.
 */
public final class TestServer implements AutoCloseable {

    public final List<String> passwords = new CopyOnWriteArrayList<>();
    public final SshServer server = SshServer.setUpDefaultServer();

    public TestServer(KeyPair hostKey, String password) throws IOException {
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(KeyPairProvider.wrap(hostKey));
        server.setPasswordAuthenticator((_, given, _) -> {
            passwords.add(given);
            return given.equals(password);
        });
        server.setPublickeyAuthenticator(null);
        server.setKeyboardInteractiveAuthenticator(null);
        server.setForwardingFilter(AcceptAllForwardingFilter.INSTANCE);
        server.setShellFactory(_ -> new Shell());
    }

    public static KeyPair ecKey() throws Exception {
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        return generator.generateKeyPair();
    }

    public static KeyPair rsaKey() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    /** Serves the files of a folder, which becomes the root of the server. */
    public SftpSubsystemFactory serveFiles(Path root) {
        var sftp = new SftpSubsystemFactory();
        server.setSubsystemFactories(List.of(sftp));
        server.setFileSystemFactory(new VirtualFileSystemFactory(root));
        return sftp;
    }

    public TestServer start() throws IOException {
        server.start();
        return this;
    }

    public TestServer startOn(int port) throws IOException {
        server.setPort(port);
        return start();
    }

    public void requireMethods(String methods) {
        CoreModuleProperties.AUTH_METHODS.set(server, methods);
    }

    public int port() {
        return server.getPort();
    }

    @Override
    public void close() throws IOException {
        server.stop(true);
    }

    private static final class Shell implements Command, Runnable {

        private InputStream input;
        private OutputStream output;
        private ExitCallback exit;
        private Thread thread;
        private volatile String user;

        @Override
        public void setInputStream(InputStream in) {
            input = in;
        }

        @Override
        public void setOutputStream(OutputStream out) {
            output = out;
        }

        @Override
        public void setErrorStream(OutputStream err) {
        }

        @Override
        public void setExitCallback(ExitCallback callback) {
            exit = callback;
        }

        @Override
        public void start(ChannelSession channel, Environment environment) {
            user = environment.getEnv().get(Environment.ENV_USER);
            report(environment);
            environment.addSignalListener((_, _) -> report(environment), Signal.WINCH);
            thread = Thread.ofVirtual().start(this);
        }

        private void report(Environment environment) {
            var values = environment.getEnv();
            print("[" + values.get(Environment.ENV_TERM) + " " + values.get(Environment.ENV_COLUMNS) + "x"
                    + values.get(Environment.ENV_LINES) + "]\r\n");
        }

        private synchronized void print(String text) {
            try {
                output.write(text.getBytes(UTF_8));
                output.flush();
            } catch (IOException _) {
                // The client is gone.
            }
        }

        @Override
        public void run() {
            try {
                var line = new StringBuilder();
                boolean sudo = false;
                for (int next = input.read(); next >= 0; next = input.read()) {
                    if (next != '\r' && (!sudo || next != '\n')) {
                        line.append((char) next);
                        continue;
                    }
                    if (sudo) {
                        print("\r\nsudo:" + line + "\r\n");
                        sudo = false;
                        line.setLength(0);
                        continue;
                    }
                    if (line.toString().equals("sudo")) {
                        print("[sudo] password for " + user + ": ");
                        sudo = true;
                        line.setLength(0);
                        continue;
                    }
                    if (line.toString().startsWith("exit ")) {
                        exit.onExit(Integer.parseInt(line.substring(5)));
                        return;
                    }
                    print("echo:" + line + "\r\n");
                    line.setLength(0);
                }
            } catch (IOException _) {
                // The client is gone.
            }
        }

        @Override
        public void destroy(ChannelSession channel) {
            thread.interrupt();
        }
    }
}
