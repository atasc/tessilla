package app.tessilla.testing;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** A tiny WebDAV server on the loopback interface, which can also behave badly. */
public final class WebDavServer implements AutoCloseable {

    /** Method and path of each request, escaped as it was sent. */
    public final List<String> requests = new CopyOnWriteArrayList<>();
    public final List<String> authorizations = new CopyOnWriteArrayList<>();
    public final Map<String, byte[]> files = new ConcurrentHashMap<>();
    public final Set<String> folders = new ConcurrentSkipListSet<>(Set.of("/"));
    /** Sent before the hash of each file, or null for no tag. */
    public volatile String tagPrefix = "\"";
    /** Whether the conditions of the requests are checked. */
    public volatile boolean conditions = true;
    /** Answer to every request, or 0 for the right one. */
    public volatile int status;
    public volatile String location = "";
    /** Whether a file that is saved loses its end. */
    public volatile boolean truncates;
    /** Called when a request to save arrives, before its conditions are checked. */
    public volatile Runnable beforeSave = () -> { };

    private final String authorization;
    private final HttpServer server;

    public WebDavServer(String user, String password) throws IOException {
        authorization = "Basic " + Base64.getEncoder().encodeToString(
                (user + ":" + password).getBytes(StandardCharsets.UTF_8));
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            try (exchange) {
                answer(exchange);
            }
        });
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void answer(HttpExchange exchange) throws IOException {
        var path = exchange.getRequestURI().getRawPath();
        var headers = exchange.getRequestHeaders();
        var body = exchange.getRequestBody().readAllBytes();
        requests.add(exchange.getRequestMethod() + " " + path);
        authorizations.add(String.valueOf(headers.getFirst("Authorization")));
        if (status != 0) {
            if (!location.isEmpty()) {
                exchange.getResponseHeaders().set("Location", location);
            }
            exchange.sendResponseHeaders(status, -1);
        } else if (!authorization.equals(headers.getFirst("Authorization"))) {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Basic realm=\"test\"");
            exchange.sendResponseHeaders(401, -1);
        } else {
            switch (exchange.getRequestMethod()) {
                case "GET" -> get(exchange, path);
                case "PUT" -> put(exchange, path, body);
                case "MKCOL" -> exchange.sendResponseHeaders(
                        !folders.contains(parent(path)) ? 409 : folders.add(path) ? 201 : 405, -1);
                default -> exchange.sendResponseHeaders(405, -1);
            }
        }
    }

    private void get(HttpExchange exchange, String path) throws IOException {
        var file = files.get(path);
        if (file == null) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        if (tagPrefix != null) {
            exchange.getResponseHeaders().set("ETag", tag(file));
        }
        exchange.sendResponseHeaders(200, file.length == 0 ? -1 : file.length);
        exchange.getResponseBody().write(file);
    }

    private void put(HttpExchange exchange, String path, byte[] body) throws IOException {
        beforeSave.run();
        var headers = exchange.getRequestHeaders();
        var file = files.get(path);
        var match = headers.getFirst("If-Match");
        if (!folders.contains(parent(path))) {
            exchange.sendResponseHeaders(409, -1);
        } else if (conditions && (file != null && "*".equals(headers.getFirst("If-None-Match"))
                || match != null && (file == null || !match.equals(tag(file))))) {
            exchange.sendResponseHeaders(412, -1);
        } else {
            files.put(path, truncates ? Arrays.copyOf(body, body.length / 2) : body);
            exchange.sendResponseHeaders(file == null ? 201 : 204, -1);
        }
    }

    private String tag(byte[] file) {
        return tagPrefix + Integer.toHexString(Arrays.hashCode(file)) + "\"";
    }

    /** The folder that contains a file or another folder. */
    private static String parent(String path) {
        var name = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        return name.substring(0, name.lastIndexOf('/') + 1);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
