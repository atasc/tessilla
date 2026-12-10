package app.tessilla.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static app.tessilla.i18n.Texts.tr;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * The HTTP transport of the Model Context Protocol ("Streamable HTTP"), without streams: each
 * request gets one JSON answer. It listens only on this computer, and only answers who sends the
 * token. Requests from web pages are refused, so that a site cannot use it through the browser.
 */
public final class McpHttpServer implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(McpHttpServer.class);
    public static final String PATH = "/mcp";
    private static final int MAX_REQUEST_BYTES = 64 * 1024 * 1024;
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]", "::1");

    private final HttpServer server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final McpProtocol protocol;
    private final byte[] expected;
    private final byte[] expectedFromPanel;

    /** Bound while a request of the panel of Tessilla is handled: the panel asked the user already. */
    private static final ScopedValue<Boolean> FROM_PANEL = ScopedValue.newInstance();

    private McpHttpServer(HttpServer server, McpProtocol protocol, String token, String panelToken) {
        this.server = server;
        this.protocol = protocol;
        this.expected = ("Bearer " + token).getBytes(UTF_8);
        this.expectedFromPanel = ("Bearer " + panelToken).getBytes(UTF_8);
    }

    /** @param port 0 to choose a free one */
    public static McpHttpServer start(int port, String token, McpProtocol protocol) throws IOException {
        return start(port, token, McpSettings.newToken(), protocol);
    }

    /**
     * @param port       0 to choose a free one
     * @param panelToken what the panel of Tessilla sends instead of the token
     */
    public static McpHttpServer start(int port, String token, String panelToken, McpProtocol protocol)
            throws IOException {
        if (token.length() < 16 || panelToken.length() < 16) {
            throw new IllegalArgumentException("The token is too short");
        }
        var http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        var server = new McpHttpServer(http, protocol, token, panelToken);
        http.createContext(PATH, server::serve);
        http.setExecutor(server.executor);
        http.start();
        LOG.info("MCP server listening on {}", server.url());
        return server;
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public String url() {
        return "http://127.0.0.1:" + port() + PATH;
    }

    private void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!fromThisComputer(exchange)) {
                refused(exchange, 403);
                send(exchange, 403, "Forbidden");
                return;
            }
            var given = exchange.getRequestHeaders().getFirst("Authorization");
            var bytes = given == null ? new byte[0] : given.getBytes(UTF_8);
            boolean fromPanel = MessageDigest.isEqual(bytes, expectedFromPanel);
            if (!fromPanel && !MessageDigest.isEqual(bytes, expected)) {
                refused(exchange, 401);
                exchange.getResponseHeaders().add("WWW-Authenticate", "Bearer");
                send(exchange, 401, "Unauthorized");
                return;
            }
            switch (exchange.getRequestMethod()) {
                case "POST" -> ScopedValue.where(FROM_PANEL, fromPanel).call(() -> {
                    post(exchange);
                    return null;
                });
                // There is no stream of messages from the server, and nothing to end.
                case "GET", "DELETE" -> {
                    exchange.getResponseHeaders().add("Allow", "POST");
                    send(exchange, 405, "Method Not Allowed");
                }
                default -> send(exchange, 405, "Method Not Allowed");
            }
        } catch (IOException | RuntimeException e) {
            LOG.debug("MCP request failed", e);
        }
    }

    /** Whether the request being handled comes from the panel of Tessilla, which asked the user already. */
    public static boolean fromPanel() {
        return FROM_PANEL.orElse(false);
    }

    private void post(HttpExchange exchange) throws IOException {
        var body = exchange.getRequestBody().readNBytes(MAX_REQUEST_BYTES + 1);
        if (body.length > MAX_REQUEST_BYTES) {
            send(exchange, 413, "Payload Too Large");
            return;
        }
        var answer = protocol.handle(new String(body, UTF_8));
        if (answer.isEmpty()) {
            exchange.sendResponseHeaders(202, -1);
            return;
        }
        var bytes = McpProtocol.JSON.writeValueAsBytes(answer.get());
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private void refused(HttpExchange exchange, int status) {
        var headers = exchange.getRequestHeaders();
        var origin = headers.getFirst("Origin");
        protocol.activity().note(tr("mcp.refused"), origin != null ? origin : String.valueOf(headers.getFirst("Host")),
                true, tr(status == 401 ? "mcp.wrongToken" : "mcp.notLocal"));
    }

    /** Browsers send the page that makes the request; other clients send nothing. */
    private static boolean fromThisComputer(HttpExchange exchange) {
        var origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null && !isLocal(origin)) {
            return false;
        }
        var host = exchange.getRequestHeaders().getFirst("Host");
        return host == null || isLocal("http://" + host);
    }

    private static boolean isLocal(String address) {
        try {
            var host = URI.create(address).getHost();
            return host != null && LOCAL_HOSTS.contains(host.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    private static void send(HttpExchange exchange, int status, String text) throws IOException {
        var bytes = text.getBytes(UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    /** Stops listening. Requests still running end by themselves. */
    @Override
    public void close() {
        server.stop(0);
        executor.shutdown();
        LOG.info("MCP server stopped");
    }
}
