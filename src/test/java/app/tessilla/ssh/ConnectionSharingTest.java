package app.tessilla.ssh;

import app.tessilla.ssh.PortForward.Kind;
import app.tessilla.testing.FakePrompts;
import app.tessilla.testing.Fx;
import app.tessilla.testing.HostileRequest;
import app.tessilla.testing.OpenSshServer;
import app.tessilla.testing.TestServer;
import app.tessilla.vault.Secret;
import org.apache.sshd.common.channel.Channel;
import org.apache.sshd.common.session.ConnectionService;
import org.apache.sshd.common.session.helpers.AbstractSession;
import org.apache.sshd.common.util.net.SshdSocketAddress;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.forward.TcpForwardingFilter.Type;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class ConnectionSharingTest {

    @TempDir
    Path directory;

    private final List<AutoCloseable> resources = new ArrayList<>();
    private SshEnvironment environment;

    @BeforeEach
    void setUp() {
        environment = new SshEnvironment(
                new KnownHosts(directory.resolve("known_hosts"), List.of()), Optional.empty(), List.of());
    }

    @AfterEach
    void tearDown() throws Exception {
        for (var resource : resources.reversed()) {
            resource.close();
        }
        assertTrue(Fx.waitUntil(() -> environment.connections().isEmpty(), 5_000),
                "a closed connection, and maybe its password, is still remembered");
    }

    // --- Sharing ---

    @Test
    void sharesOneLoginAndEndsOnlyTheClosedShell() throws Exception {
        var server = server();
        var prompts = FakePrompts.answering("segreta");
        var spec = ConnectionSpec.shared(route(server));
        var first = open(spec, prompts);
        var second = open(spec, prompts);
        assertEquals(1, sessions(server));
        assertEquals(2, shells(server));
        assertEquals(1, server.passwords.size());

        first.close();
        assertTrue(Fx.waitUntil(() -> shells(server) == 1, 5_000), "the closed shell is still running on the server");
        assertEquals(1, sessions(server));
        assertTrue(second.busy());
        assertEcho(second, "ancora");

        second.close();
        second.close();
        assertTrue(Fx.waitUntil(() -> sessions(server) == 0, 5_000), "the connection was not closed");
        open(spec, prompts);
        assertEquals(2, server.passwords.size(), "a closed connection must not be reused");
    }

    /** Something that never finishes, for example because the server is stuck, must not keep it open. */
    @Test
    void closedTerminalsKeepTheirConnectionOnlyForAShortTime() throws Exception {
        var server = server();
        var prompts = FakePrompts.answering("segreta");
        var spec = ConnectionSpec.shared(route(server));

        var quick = open(spec, prompts);
        var files = quick.files().orElseThrow();
        var first = files.hold();
        var second = files.hold();
        quick.close();
        first.close();
        first.close();
        Thread.sleep(500);
        assertEquals(1, sessions(server), "something still needs the connection");
        assertEquals(0, shells(server));
        // Java waits only for threads like this one before it ends.
        assertTrue(Thread.getAllStackTraces().keySet().stream()
                .anyMatch(thread -> thread.getName().equals("ssh-finish") && !thread.isDaemon()));
        second.close();
        assertTrue(Fx.waitUntil(() -> sessions(server) == 0, 2_000), "the connection was not closed");
        assertThrows(IOException.class, files::hold);

        var stuck = open(spec, prompts);
        var never = stuck.files().orElseThrow();
        never.hold();
        long start = System.nanoTime();
        stuck.close();
        assertTrue(Fx.waitUntil(() -> sessions(server) == 0, 8_000), "the connection is still open");
        assertTrue(System.nanoTime() - start > 4_000_000_000L, "closed too early");
        assertThrows(IOException.class, never::hold);
    }

    @Test
    void onlyEqualConnectionsAreShared() throws Exception {
        var server = server();
        var prompts = FakePrompts.answering("segreta");
        var plain = route(server);
        open(ConnectionSpec.shared(plain), prompts);
        open(ConnectionSpec.separate(plain), prompts);
        open(ConnectionSpec.separate(plain), prompts);
        assertEquals(3, sessions(server));
        var forward = new PortForward(Kind.LOCAL, "", freePort(), "127.0.0.1", 9);
        open(new ConnectionSpec(plain, List.of(forward), true), prompts);
        assertEquals(4, sessions(server));
        for (var password : List.of("segreta", "vecchia")) {
            var saved = new SshHost("127.0.0.1", server.port(), "anna", AuthMethod.PASSWORD, Optional.empty(),
                    Optional.of(new Secret(password)));
            open(ConnectionSpec.shared(SshRoute.direct(saved)), prompts);
        }
        assertEquals(6, sessions(server), "a changed password must be used for a new login");
        assertFalse(ConnectionSpec.shared(SshRoute.direct(new SshHost("h", 22, "a", AuthMethod.PASSWORD,
                Optional.empty(), Optional.of(new Secret("segretissima"))))).toString().contains("segretissima"));
    }

    @Test
    void terminalsOpenedTogetherLogInOnce() throws Exception {
        var server = server();
        trust(server);
        var first = new FakePrompts(_ -> null);
        var second = FakePrompts.answering("segreta");
        var spec = ConnectionSpec.shared(route(server));
        var firstResult = openLater(spec, first);
        assertTrue(Fx.waitUntil(() -> first.results.size() == 1, 5_000));
        var secondResult = openLater(spec, second);
        Thread.sleep(300);
        assertFalse(secondResult.isDone());
        assertTrue(second.asked.isEmpty(), "the second terminal must wait for the first");
        first.results.getFirst().complete(Optional.of(List.of("segreta")));
        firstResult.join();
        secondResult.join();
        assertTrue(second.asked.isEmpty());
        assertEquals(1, sessions(server));
    }

    @Test
    void aWaitingTerminalConnectsByItselfIfTheFirstGivesUp() throws Exception {
        var server = server();
        trust(server);
        var first = new FakePrompts(_ -> null);
        var second = FakePrompts.answering("segreta");
        var spec = ConnectionSpec.shared(route(server));
        var firstResult = openLater(spec, first);
        assertTrue(Fx.waitUntil(() -> first.results.size() == 1, 5_000));
        var secondResult = openLater(spec, second);
        first.results.getFirst().complete(Optional.empty());
        assertThrows(Exception.class, firstResult::join);
        assertTrue(secondResult.join().busy());
        assertEquals(1, second.asked.size());
    }

    @Test
    void aWaitingTerminalCanBeClosed() throws Exception {
        var server = server();
        trust(server);
        var first = new FakePrompts(_ -> null);
        var spec = ConnectionSpec.shared(route(server));
        var firstResult = openLater(spec, first);
        assertTrue(Fx.waitUntil(() -> first.results.size() == 1, 5_000));
        var problem = new AtomicReference<Exception>();
        var waiting = Thread.ofPlatform().start(() -> {
            try {
                open(spec, FakePrompts.answering("segreta"));
            } catch (Exception e) {
                problem.set(e);
            }
        });
        Thread.sleep(200);
        waiting.interrupt();
        assertTrue(waiting.join(Duration.ofSeconds(5)), "still waiting");
        assertTrue(problem.get() instanceof SshCancelled);
        first.results.getFirst().complete(Optional.of(List.of("segreta")));
        assertTrue(firstResult.join().busy());
    }

    @Test
    void opensAnotherConnectionWhenTheServerRefusesMoreShells() throws Exception {
        var server = register(new OpenSshServer(directory, "MaxSessions 2"));
        var host = new SshHost("127.0.0.1", server.port(), System.getProperty("user.name"), AuthMethod.KEY,
                Optional.of(server.key()));
        var spec = ConnectionSpec.shared(SshRoute.direct(host));
        var prompts = FakePrompts.answering("no");
        var terminals = new ArrayList<SshTerminal>();
        for (int i = 0; i < 5; i++) {
            terminals.add(open(spec, prompts));
        }
        assertTrue(terminals.stream().allMatch(SshTerminal::busy));
        // Three connections with 2, 2 and 1 shells: each terminal sees the ports of its own one.
        assertEquals(3, terminals.stream().map(terminal -> terminal.forwards().orElseThrow()).distinct().count());

        // A closed shell makes room for a new one.
        terminals.getFirst().close();
        assertTrue(Fx.waitUntil(() -> !terminals.getFirst().busy(), 5_000));
        Thread.sleep(300);
        terminals.add(open(spec, prompts));
        assertEquals(3, terminals.stream().skip(1)
                .map(terminal -> terminal.forwards().orElseThrow()).distinct().count());
    }

    @Test
    void lostConnectionsAreNotReused() throws Exception {
        var key = TestServer.ecKey();
        var server = register(new TestServer(key, "segreta")).start();
        int port = server.port();
        var spec = ConnectionSpec.shared(route(server));
        var prompts = FakePrompts.answering("segreta");
        var first = open(spec, prompts);
        var second = open(spec, prompts);
        server.close();
        assertTrue(Fx.waitUntil(() -> !first.busy() && !second.busy(), 5_000));
        var again = register(new TestServer(key, "segreta")).startOn(port);
        // The old terminals are still open in their panes.
        assertTrue(open(spec, prompts).busy());
        assertTrue(open(spec, prompts).busy());
        assertEquals(1, sessions(again));
    }

    // --- Ports ---

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void forwardsRealTrafficInEveryDirection(boolean openSsh) throws Exception {
        var route = openSsh ? openSshRoute() : route(server());
        int service = echoService();
        var local = new PortForward(Kind.LOCAL, "", freePort(), "127.0.0.1", service);
        var remote = new PortForward(Kind.REMOTE, "", freePort(), "127.0.0.1", service);
        var dynamic = new PortForward(Kind.DYNAMIC, "", freePort(), "", 0);
        var spec = new ConnectionSpec(route, List.of(local, remote, dynamic), true);
        var prompts = FakePrompts.answering("segreta");
        var terminal = open(spec, prompts);
        var shared = open(spec, prompts);
        var forwards = terminal.forwards().orElseThrow();
        assertEquals(forwards, shared.forwards().orElseThrow(), "shared terminals must not open the ports twice");
        assertTrue(forwards.list().stream().allMatch(PortForwards.Status::active), forwards.list().toString());

        assertEquals("ciao", echo(new Socket(), local.bindPort()));
        assertEquals("ciao", echo(new Socket(), remote.bindPort()));
        var proxy = new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", dynamic.bindPort()));
        assertEquals("ciao", echo(new Socket(proxy), service));

        // They stay open until the last terminal closes.
        terminal.close();
        assertEquals("ciao", echo(new Socket(), local.bindPort()));
        for (var forward : List.of(local, remote, dynamic)) {
            forwards.stop(forward);
            assertTrue(Fx.waitUntil(() -> !accepts(forward.bindPort()), 5_000), forward.label());
        }
        assertTrue(forwards.list().isEmpty());
        assertTrue(forwards.start(local).active());
        assertEquals("ciao", echo(new Socket(), local.bindPort()));
        shared.close();
        assertTrue(Fx.waitUntil(() -> !accepts(local.bindPort()), 5_000), "the port must close with the connection");
    }

    /** A hostile server must not reach other services through this computer. */
    @Test
    void serversReachOnlyTheTargetsOfActiveRemotePorts() throws Exception {
        var filter = new IncomingFilter();
        var target = new SshdSocketAddress("127.0.0.1", 5432);
        assertFalse(filter.canConnect(Type.Forwarded, target, null));
        filter.allowOnly(Set.of(target));
        assertTrue(filter.canConnect(Type.Forwarded, new SshdSocketAddress("127.0.0.1", 5432), null));
        assertFalse(filter.canConnect(Type.Forwarded, new SshdSocketAddress("127.0.0.1", 5433), null));
        assertFalse(filter.canConnect(Type.Forwarded, new SshdSocketAddress("10.0.0.1", 5432), null));
        assertFalse(filter.canConnect(Type.Direct, target, null), "the server must not choose the address");
        assertFalse(filter.canListen(target, null));
        assertFalse(filter.canForwardAgent(null, ""));
        assertFalse(filter.canForwardX11(null, ""));

        // A real server asks this computer to connect to a service that is not forwarded.
        var server = server();
        var connections = new AtomicInteger();
        int service = echoService(connections);
        var remote = new PortForward(Kind.REMOTE, "", freePort(), "127.0.0.1", service);
        var terminal = open(new ConnectionSpec(route(server), List.of(remote), true),
                FakePrompts.answering("segreta"));
        for (var kind : List.of("direct-tcpip", "forwarded-tcpip")) {
            assertThrows(IOException.class, () -> HostileRequest.send(server, kind, "127.0.0.1", service), kind);
            assertTrue(terminal.busy(), kind + " closed the terminal");
        }
        assertEquals(0, connections.get(), "the client connected to an address chosen by the server");
        assertEquals("ciao", echo(new Socket(), remote.bindPort()));
        assertEquals(1, connections.get());

        // Once it is stopped, its target is refused too.
        terminal.forwards().orElseThrow().stop(remote);
        assertThrows(IOException.class, () ->
                HostileRequest.send(server, "forwarded-tcpip", "127.0.0.1", remote.bindPort()));
        assertEquals(1, connections.get());
        assertTrue(terminal.busy());
        assertEcho(terminal, "funziona");
    }

    @Test
    void aPortThatCannotOpenDoesNotStopTheTerminal() throws Exception {
        int service = echoService();
        try (var busy = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            var occupied = new PortForward(Kind.LOCAL, "", busy.getLocalPort(), "127.0.0.1", service);
            var refused = new PortForward(Kind.REMOTE, "", busy.getLocalPort(), "127.0.0.1", service);
            var good = new PortForward(Kind.LOCAL, "", freePort(), "127.0.0.1", service);
            var terminal = open(new ConnectionSpec(openSshRoute(), List.of(occupied, refused, good), true),
                    FakePrompts.answering("no"));
            var forwards = terminal.forwards().orElseThrow();
            assertEquals(List.of(false, false, true),
                    forwards.list().stream().map(PortForwards.Status::active).toList());
            assertTrue(forwards.list().get(0).problem().contains("occupata"));
            assertTrue(forwards.list().get(1).problem().contains("server"));
            assertTrue(terminal.busy());
            busy.close();
            assertTrue(forwards.start(occupied).active(), "it must be possible to try again");
            assertEquals("ciao", echo(new Socket(), occupied.bindPort()));
        }
    }

    /** By default, only programs on this computer can use a port. */
    @Test
    void portsListenOnlyOnThisComputerByDefault() throws Exception {
        var forward = new PortForward(Kind.LOCAL, " ", freePort(), "127.0.0.1", echoService());
        assertEquals("127.0.0.1", forward.bindHost());
        assertFalse(forward.reachableByOthers());
        assertTrue(new PortForward(Kind.DYNAMIC, "0.0.0.0", 1080, "", 0).reachableByOthers());
        open(new ConnectionSpec(openSshRoute(), List.of(forward), true), FakePrompts.answering("no"));
        assertTrue(accepts(forward.bindPort()));
        try (var socket = new Socket()) {
            // Another address of this computer, which a port open to everyone would accept.
            assertThrows(IOException.class, () ->
                    socket.connect(new InetSocketAddress("127.0.0.2", forward.bindPort()), 1_000));
        }
        for (var wrong : List.of("-x", "a b", "a;b")) {
            assertThrows(IllegalArgumentException.class, () -> new PortForward(Kind.LOCAL, wrong, 80, "a", 80));
            assertThrows(IllegalArgumentException.class, () -> new PortForward(Kind.LOCAL, "", 80, wrong, 80));
        }
        assertThrows(IllegalArgumentException.class, () -> new PortForward(Kind.LOCAL, "", 0, "a", 80));
        assertThrows(IllegalArgumentException.class, () -> new PortForward(Kind.REMOTE, "", 80, "", 80));
    }

    // --- Helpers ---

    private TestServer server() throws Exception {
        return register(new TestServer(TestServer.ecKey(), "segreta")).start();
    }

    private static SshRoute route(TestServer server) {
        return SshRoute.direct(new SshHost("127.0.0.1", server.port(), "anna", AuthMethod.PASSWORD, Optional.empty()));
    }

    private SshRoute openSshRoute() throws Exception {
        var server = register(new OpenSshServer(directory));
        return SshRoute.direct(new SshHost("127.0.0.1", server.port(), System.getProperty("user.name"),
                AuthMethod.KEY, Optional.of(server.key())));
    }

    private void trust(TestServer server) throws Exception {
        environment.knownHosts().add(route(server).destination(),
                server.server.getKeyPairProvider().loadKeys(null).iterator().next().getPublic());
    }

    private SshTerminal open(ConnectionSpec spec, FakePrompts prompts) throws IOException {
        return register(SshTerminal.open(spec, environment, prompts, 80, 24));
    }

    private CompletableFuture<SshTerminal> openLater(ConnectionSpec spec, FakePrompts prompts) {
        var result = new CompletableFuture<SshTerminal>();
        Thread.ofPlatform().start(() -> {
            try {
                result.complete(open(spec, prompts));
            } catch (IOException | RuntimeException e) {
                result.completeExceptionally(e);
            }
        });
        return result;
    }

    private synchronized <T extends AutoCloseable> T register(T resource) {
        resources.add(resource);
        return resource;
    }

    private static int sessions(TestServer server) {
        return server.server.getActiveSessions().size();
    }

    private static long shells(TestServer server) {
        return server.server.getActiveSessions().stream()
                .flatMap(session -> channels(session).stream())
                .filter(channel -> channel instanceof ChannelSession && channel.isOpen())
                .count();
    }

    private static List<Channel> channels(AbstractSession session) {
        var service = session.getService(ConnectionService.class);
        return service instanceof org.apache.sshd.common.session.helpers.AbstractConnectionService connection
                ? List.copyOf(connection.getChannels())
                : List.of();
    }

    private static void assertEcho(SshTerminal terminal, String text) throws Exception {
        terminal.input().write((text + "\r").getBytes(UTF_8));
        var received = new StringBuilder();
        var buffer = new byte[256];
        while (!received.toString().contains("echo:" + text)) {
            int read = terminal.output().read(buffer);
            assertTrue(read >= 0, "the shell ended");
            received.append(new String(buffer, 0, read, UTF_8));
        }
    }

    private int echoService() throws IOException {
        return echoService(new AtomicInteger());
    }

    private int echoService(AtomicInteger connections) throws IOException {
        var service = register(new ServerSocket(0, 10, InetAddress.getLoopbackAddress()));
        Thread.ofVirtual().start(() -> {
            while (!service.isClosed()) {
                try {
                    var client = service.accept();
                    connections.incrementAndGet();
                    Thread.ofVirtual().start(() -> {
                        try (client) {
                            client.getInputStream().transferTo(client.getOutputStream());
                        } catch (IOException _) {
                            // The client is gone.
                        }
                    });
                } catch (IOException _) {
                    return;
                }
            }
        });
        return service.getLocalPort();
    }

    private static String echo(Socket socket, int port) throws IOException {
        try (socket) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
            socket.setSoTimeout(5_000);
            socket.getOutputStream().write("ciao".getBytes(UTF_8));
            return new String(socket.getInputStream().readNBytes(4), UTF_8);
        }
    }

    private static boolean accepts(int port) {
        try (var _ = new Socket(InetAddress.getLoopbackAddress(), port)) {
            return true;
        } catch (IOException _) {
            return false;
        }
    }

    private static int freePort() throws IOException {
        try (var probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return probe.getLocalPort();
        }
    }
}
