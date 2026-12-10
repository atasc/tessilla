package app.tessilla.mcp;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class McpHttpServerTest {

    private static final String TOKEN = McpSettings.newToken();
    private static final String PANEL_TOKEN = McpSettings.newToken();
    private static final String PING = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";

    private final McpActivity activity = new McpActivity(null);
    private McpHttpServer server;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        var echo = Tool.named("echo", "Repeats").text("text", "What to repeat", true)
                .reading(arguments -> arguments.text("text"));
        var asker = Tool.named("asker", "Says who asks").reading(_ -> McpHttpServer.fromPanel() ? "pannello" : "altro");
        server = McpHttpServer.start(0, TOKEN, PANEL_TOKEN,
                new McpProtocol(List.of(echo, asker), "1.0", "Test", activity));
    }

    @AfterEach
    void stop() {
        server.close();
        client.close();
    }

    @Test
    void answersOnlyWhoSendsTheToken() throws Exception {
        var answer = post(PING, "Bearer " + TOKEN, null);
        assertEquals(200, answer.statusCode());
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}", answer.body());
        assertTrue(answer.headers().firstValue("Content-Type").orElseThrow().startsWith("application/json"));

        assertEquals(401, post(PING, null, null).statusCode());
        assertEquals(401, post(PING, "Bearer " + TOKEN + "x", null).statusCode());
        assertEquals(401, post(PING, "Bearer " + McpSettings.newToken(), null).statusCode());
        var refused = activity.log().entries();
        assertEquals(3, refused.size());
        assertEquals("Richiesta rifiutata", refused.getFirst().action());
        assertEquals("token mancante o sbagliato", refused.getFirst().detail());
    }

    @Test
    void knowsWhenThePanelAsks() throws Exception {
        var call = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"asker\",\"arguments\":{}}}";
        assertTrue(post(call, "Bearer " + PANEL_TOKEN, null).body().contains("pannello"));
        assertTrue(post(call, "Bearer " + TOKEN, null).body().contains("altro"));
        assertEquals(401, post(call, "Bearer " + PANEL_TOKEN + "x", null).statusCode());
        assertFalse(McpHttpServer.fromPanel());
    }

    @Test
    void refusesWebPages() throws Exception {
        assertEquals(403, post(PING, "Bearer " + TOKEN, "https://example.com").statusCode());
        assertEquals("https://example.com", activity.log().entries().getFirst().target());
        assertEquals("non viene da questo computer", activity.log().entries().getFirst().detail());
        assertEquals(200, post(PING, "Bearer " + TOKEN, "http://localhost:3000").statusCode());
    }

    @Test
    void acceptsNotificationsAndCallsTools() throws Exception {
        assertEquals(202, post("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
                "Bearer " + TOKEN, null).statusCode());
        var called = post("{\"jsonrpc\":\"2.0\",\"id\":\"a\",\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"echo\",\"arguments\":{\"text\":\"città\"}}}", "Bearer " + TOKEN, null);
        assertTrue(called.body().contains("\"text\":\"città\""), called.body());
        assertTrue(called.body().contains("\"isError\":false"), called.body());

        var get = client.send(HttpRequest.newBuilder(URI.create(server.url())).header("Authorization", "Bearer " + TOKEN)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(405, get.statusCode());
    }

    private HttpResponse<String> post(String body, String authorization, String origin) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(server.url()))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (origin != null) {
            request.header("Origin", origin);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
