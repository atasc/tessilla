package app.tessera.mcp;

import app.tessera.mcp.ClaudeChat.Event;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class ClaudeChatTest {

    @TempDir
    Path directory;

    private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();

    @Test
    void talksWithClaudeAndAnswersItsQuestions() throws Exception {
        var fake = new FakeClaude(directory);
        try (var chat = new ClaudeChat(fake.launcher(), events::add)) {
            chat.send("quanto spazio c'è?");
            assertEquals(new ClaudeChat.Started("claude-test"), next());
            assertEquals(new ClaudeChat.TextDelta("Controllo "), next());
            assertEquals(new ClaudeChat.Text("Controllo lo spazio."), next());
            var use = assertInstanceOf(ClaudeChat.ToolUse.class, next());
            assertEquals("mcp__tessera__run_command", use.name());
            assertEquals("df -h", use.input().path("command").asString());
            // The message of an agent is skipped.
            var permission = assertInstanceOf(ClaudeChat.Permission.class, next());
            assertEquals("r1", permission.requestId());
            assertEquals("Spazio su disco", permission.description());
            assertTrue(permission.canRemember());

            chat.answer(permission, ClaudeChat.Decision.ALLOW_ALWAYS);
            assertEquals(new ClaudeChat.ToolResult("t1", "/dev/sda1 89%", false), next());
            assertEquals(new ClaudeChat.Text("**Fatto**: allow 1"), next());
            assertEquals(new ClaudeChat.TurnEnded(false, "ok"), next());

            chat.send("ancora");
            next();
            next();
            next();
            permission = assertInstanceOf(ClaudeChat.Permission.class, next());
            chat.answer(permission, ClaudeChat.Decision.DENY);
            next();
            assertEquals(new ClaudeChat.Text("**Fatto**: deny 0"), next());
            next();
            assertEquals(List.of(List.of()), fake.starts);
        }
    }

    @Test
    void resumesTheConversationWhenClaudeEnds() throws Exception {
        var fake = new FakeClaude(directory);
        try (var chat = new ClaudeChat(fake.launcher(), events::add)) {
            chat.send("esci");
            next();
            var exited = assertInstanceOf(ClaudeChat.Exited.class, next());
            assertEquals(3, exited.code());
            assertEquals("qualcosa non va", exited.errors());

            chat.send("di nuovo");
            next();
            assertInstanceOf(ClaudeChat.TextDelta.class, next());
            assertEquals(List.of(List.of(), List.of("--resume", "s-1")), fake.starts);

            chat.restart();
            chat.send("da capo");
            assertEquals(List.of(), fake.starts.getLast());
        }
    }

    @Test
    void reportsThatNobodySignedIn() {
        // What Claude Code 2.1 writes when it has no credentials, or they expired.
        var message = McpProtocol.JSON.readTree("""
                {"type":"assistant","error":"authentication_failed","is_api_error_message":true,"parent_tool_use_id":null,
                 "message":{"model":"<synthetic>","content":[{"type":"text","text":"Not logged in · Please run /login"}]}}
                """);
        var events = ClaudeChat.parse(message);
        assertEquals(List.of(new ClaudeChat.Failed("authentication_failed", "Not logged in · Please run /login")), events);
        assertTrue(((ClaudeChat.Failed) events.getFirst()).needsSignIn());
        var other = McpProtocol.JSON.readTree("""
                {"type":"assistant","error":"rate_limit","message":{"content":[{"type":"text","text":"Limite raggiunto"}]}}
                """);
        assertEquals(List.of(new ClaudeChat.Failed("rate_limit", "Limite raggiunto")), ClaudeChat.parse(other));
    }

    @Test
    void namesTheToolsForPeople() {
        assertEquals("tessera · run_command", ClaudeChat.toolLabel("mcp__tessera__run_command"));
        assertEquals("Bash", ClaudeChat.toolLabel("Bash"));
        var input = McpProtocol.JSON.createObjectNode().put("command", "ls -la\n/tmp").put("description", "Elenca");
        assertEquals("ls -la ⏎ /tmp", ClaudeChat.toolSummary("Bash", input));
        var tessera = McpProtocol.JSON.createObjectNode().put("connection", "c1").put("path", "/etc");
        assertEquals("connection=c1 path=/etc", ClaudeChat.toolSummary("mcp__tessera__list_files", tessera));
    }

    private Event next() throws InterruptedException {
        var event = events.poll(10, TimeUnit.SECONDS);
        assertNotNull(event, "No event from Claude");
        return event;
    }
}
