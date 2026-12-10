package app.tessilla.ssh;

import org.apache.sshd.agent.SshAgent;
import org.apache.sshd.agent.SshAgentFactory;
import org.apache.sshd.agent.SshAgentServer;
import org.apache.sshd.agent.common.AbstractAgentProxy;
import org.apache.sshd.common.FactoryManager;
import org.apache.sshd.common.channel.ChannelFactory;
import org.apache.sshd.common.session.ConnectionService;
import org.apache.sshd.common.session.Session;
import org.apache.sshd.common.util.buffer.Buffer;
import org.apache.sshd.common.util.buffer.ByteArrayBuffer;

import java.io.EOFException;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.List;

/** Talks to an SSH agent through the JDK's Unix sockets, so no native library is needed. */
final class UnixAgent extends AbstractAgentProxy {

    private static final int MAX_REPLY_BYTES = 256 * 1024;

    private final SocketChannel channel;

    private UnixAgent(Path socket) throws IOException {
        super(null);
        channel = SocketChannel.open(StandardProtocolFamily.UNIX);
        try {
            channel.connect(UnixDomainSocketAddress.of(socket));
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    /** Creates agents used only to authenticate: forwarding the agent to a server is never allowed. */
    static SshAgentFactory factory(Path socket) {
        return new SshAgentFactory() {
            @Override
            public List<ChannelFactory> getChannelForwardingFactories(FactoryManager manager) {
                return List.of();
            }

            @Override
            public SshAgent createClient(Session session, FactoryManager manager) throws IOException {
                return new UnixAgent(socket);
            }

            @Override
            public SshAgentServer createServer(ConnectionService service) {
                throw new UnsupportedOperationException("Agent forwarding is disabled");
            }
        };
    }

    /** Sends a message, which starts with four bytes reserved for its length, and reads the reply. */
    @Override
    protected synchronized Buffer request(Buffer buffer) throws IOException {
        var message = ByteBuffer.wrap(buffer.getCompactData());
        message.putInt(0, message.remaining() - Integer.BYTES);
        while (message.hasRemaining()) {
            channel.write(message);
        }
        int length = read(Integer.BYTES).getInt(0);
        if (length < 1 || length > MAX_REPLY_BYTES) {
            throw new IOException("Invalid reply from the SSH agent");
        }
        return new ByteArrayBuffer(read(length).array());
    }

    private ByteBuffer read(int length) throws IOException {
        var buffer = ByteBuffer.allocate(length);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer) < 0) {
                throw new EOFException("The SSH agent closed the connection");
            }
        }
        return buffer;
    }

    @Override
    public boolean isOpen() {
        return channel.isOpen();
    }

    @Override
    public void close() throws IOException {
        channel.close();
        super.close();
    }
}
