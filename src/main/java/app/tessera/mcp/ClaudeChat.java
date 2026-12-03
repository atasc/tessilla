package app.tessera.mcp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * A conversation with Claude Code, which runs without a terminal and talks JSON, one message per
 * line, like the Agent SDK does. Claude asks here before it uses a tool, unless its settings allow
 * the tool already. Events arrive on a thread of their own. Thread-safe.
 */
public final class ClaudeChat implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(ClaudeChat.class);
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final int MAX_ERRORS = 4_000;

    /** What happens in the conversation. */
    public sealed interface Event {
    }

    /** Claude is ready, with this model. */
    public record Started(String model) implements Event {
    }

    /** A piece of the answer, while it is written. */
    public record TextDelta(String text) implements Event {
    }

    /** A paragraph of the answer, complete: it replaces the pieces that came before it. */
    public record Text(String text) implements Event {
    }

    public record ToolUse(String id, String name, JsonNode input) implements Event {
    }

    public record ToolResult(String id, String text, boolean failed) implements Event {
    }

    /** Claude asks whether it may use a tool. It waits for {@link #answer}. */
    public record Permission(String requestId, String tool, JsonNode input, String description,
                             JsonNode suggestions) implements Event {

        public boolean canRemember() {
            return suggestions != null && suggestions.isArray() && !suggestions.isEmpty();
        }
    }

    /**
     * Claude could not answer, for example because it cannot reach its service or nobody signed in.
     * The turn ends after it, with the same text.
     */
    public record Failed(String kind, String text) implements Event {

        /** Whether signing in again would help. */
        public boolean needsSignIn() {
            return kind.equals("authentication_failed");
        }
    }

    /** Claude is done with the message: it waits for the next one. */
    public record TurnEnded(boolean failed, String text) implements Event {
    }

    /** The program ended: the next message starts it again, in the same conversation. */
    public record Exited(int code, String errors) implements Event {
    }

    /** How the user answered a {@link Permission}. */
    public enum Decision { ALLOW, ALLOW_ALWAYS, DENY }

    /** Starts the program, given the arguments that make it resume a conversation. */
    @FunctionalInterface
    public interface Launcher {
        Process start(List<String> resume) throws IOException;
    }

    private final Launcher launcher;
    private final Consumer<Event> listener;
    private Process process;
    private Writer input;
    private String session;

    public ClaudeChat(Launcher launcher, Consumer<Event> listener) {
        this.launcher = launcher;
        this.listener = listener;
    }

    /** Sends a message of the user, and starts Claude if it is not running. */
    public synchronized void send(String text) throws IOException {
        var message = NODES.objectNode();
        message.put("type", "user");
        var content = message.putObject("message");
        content.put("role", "user");
        content.put("content", text);
        write(message, true);
    }

    /** Stops what Claude is doing. The conversation goes on. */
    public synchronized void interrupt() throws IOException {
        if (running()) {
            var request = NODES.objectNode();
            request.put("type", "control_request");
            request.put("request_id", UUID.randomUUID().toString());
            request.putObject("request").put("subtype", "interrupt");
            write(request, false);
        }
    }

    public synchronized void answer(Permission permission, Decision decision) throws IOException {
        var answer = NODES.objectNode();
        if (decision == Decision.DENY) {
            answer.put("behavior", "deny");
            answer.put("message", "The user refused. Ask what to do instead.");
        } else {
            answer.put("behavior", "allow");
            answer.set("updatedInput", permission.input() == null ? NODES.objectNode() : permission.input());
            if (decision == Decision.ALLOW_ALWAYS && permission.canRemember()) {
                answer.set("updatedPermissions", permission.suggestions());
            }
        }
        var message = NODES.objectNode();
        message.put("type", "control_response");
        var response = message.putObject("response");
        response.put("subtype", "success");
        response.put("request_id", permission.requestId());
        response.set("response", answer);
        write(message, false);
    }

    /** Ends the program and forgets the conversation. */
    public synchronized void restart() {
        stop();
        session = null;
    }

    public synchronized boolean running() {
        return process != null && process.isAlive();
    }

    private void write(ObjectNode message, boolean start) throws IOException {
        if (!running()) {
            if (!start) {
                return;
            }
            launch();
        }
        input.write(McpProtocol.JSON.writeValueAsString(message));
        input.write('\n');
        input.flush();
    }

    private void launch() throws IOException {
        var started = launcher.start(session == null ? List.of() : List.of("--resume", session));
        process = started;
        input = new OutputStreamWriter(started.getOutputStream(), UTF_8);
        var errors = new StringBuilder();
        Thread.ofVirtual().name("claude-errors").start(() -> {
            try (var reader = new BufferedReader(new InputStreamReader(started.getErrorStream(), UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    synchronized (errors) {
                        errors.append(line).append('\n');
                        if (errors.length() > MAX_ERRORS) {
                            errors.delete(0, errors.length() - MAX_ERRORS);
                        }
                    }
                }
            } catch (IOException _) {
                // The program ended.
            }
        });
        Thread.ofVirtual().name("claude-output").start(() -> read(started, errors));
    }

    private void read(Process started, StringBuilder errors) {
        boolean signedOut = false;
        try (var reader = new BufferedReader(new InputStreamReader(started.getInputStream(), UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                JsonNode message;
                try {
                    message = McpProtocol.JSON.readTree(line);
                } catch (RuntimeException e) {
                    LOG.debug("Claude wrote a line that is not JSON: {}", line);
                    continue;
                }
                remember(message);
                for (var event : parse(message)) {
                    signedOut |= event instanceof Failed failed && failed.needsSignIn();
                    if (event instanceof TurnEnded && signedOut) {
                        // It read the credentials when it started: after signing in, start it again.
                        signedOut = false;
                        synchronized (this) {
                            if (process == started) {
                                stop();
                            }
                        }
                    }
                    listener.accept(event);
                }
            }
        } catch (IOException e) {
            LOG.debug("Could not read from Claude", e);
        }
        int code;
        try {
            code = started.waitFor();
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            code = -1;
        }
        String text;
        synchronized (errors) {
            text = errors.toString().strip();
        }
        synchronized (this) {
            if (process != started) {
                // Stopped on purpose, by a new conversation.
                return;
            }
            process = null;
        }
        listener.accept(new Exited(code, text));
    }

    private synchronized void remember(JsonNode message) {
        var id = message.path("session_id").asString("");
        if (!id.isEmpty()) {
            session = id;
        }
    }

    /** The events of a message of Claude, if it has any. */
    static List<Event> parse(JsonNode message) {
        var events = new ArrayList<Event>();
        // The messages of the agents that Claude starts are its own business.
        if (!message.path("parent_tool_use_id").isNull() && message.has("parent_tool_use_id")) {
            return events;
        }
        switch (message.path("type").asString("")) {
            case "system" -> {
                if ("init".equals(message.path("subtype").asString(""))) {
                    events.add(new Started(message.path("model").asString("")));
                }
            }
            case "stream_event" -> {
                var event = message.path("event");
                if ("content_block_delta".equals(event.path("type").asString(""))
                        && "text_delta".equals(event.path("delta").path("type").asString(""))) {
                    events.add(new TextDelta(event.path("delta").path("text").asString("")));
                }
            }
            case "assistant" -> {
                var error = message.path("error").asString("");
                if (!error.isEmpty() || message.path("is_api_error_message").asBoolean(false)) {
                    events.add(new Failed(error, text(message.path("message").path("content"))));
                    return events;
                }
                for (var block : message.path("message").path("content")) {
                    switch (block.path("type").asString("")) {
                        case "text" -> events.add(new Text(block.path("text").asString("")));
                        case "tool_use" -> events.add(new ToolUse(block.path("id").asString(""),
                                block.path("name").asString(""), block.path("input")));
                        default -> { }
                    }
                }
            }
            case "user" -> {
                var content = message.path("message").path("content");
                for (var block : content) {
                    if ("tool_result".equals(block.path("type").asString(""))) {
                        events.add(new ToolResult(block.path("tool_use_id").asString(""),
                                text(block.path("content")), block.path("is_error").asBoolean(false)));
                    }
                }
            }
            case "control_request" -> {
                var request = message.path("request");
                if ("can_use_tool".equals(request.path("subtype").asString(""))) {
                    events.add(new Permission(message.path("request_id").asString(""),
                            request.path("tool_name").asString(""), request.path("input"),
                            request.path("description").asString(""), request.get("permission_suggestions")));
                }
            }
            case "result" -> {
                boolean failed = message.path("is_error").asBoolean(false);
                var text = message.path("result").asString("");
                events.add(new TurnEnded(failed, failed && text.isEmpty()
                        ? message.path("subtype").asString("") : text));
            }
            default -> { }
        }
        return events;
    }

    /** The name of a tool for people: those of a server are named with the server. */
    public static String toolLabel(String name) {
        var parts = name.split("__", 3);
        return parts.length == 3 && parts[0].equals("mcp") ? parts[1] + " · " + parts[2] : name;
    }

    /** What a tool works on, on one line. */
    public static String toolSummary(String name, JsonNode input) {
        var key = switch (name) {
            case "Bash" -> "command";
            case "Read", "Write", "Edit", "NotebookEdit" -> "file_path";
            case "Grep", "Glob" -> "pattern";
            case "WebFetch" -> "url";
            case "WebSearch" -> "query";
            case "Task", "Agent" -> "description";
            default -> "";
        };
        if (!key.isEmpty() && input.path(key).isString()) {
            return McpActivity.oneLine(input.path(key).asString());
        }
        return McpActivity.describe(input);
    }

    /** The text of a result, which is a string or a list of blocks. */
    private static String text(JsonNode content) {
        if (content.isString()) {
            return content.asString();
        }
        var text = new StringBuilder();
        for (var block : content) {
            if ("text".equals(block.path("type").asString(""))) {
                if (!text.isEmpty()) {
                    text.append('\n');
                }
                text.append(block.path("text").asString(""));
            } else if (block.has("type")) {
                text.append('[').append(block.path("type").asString()).append(']');
            }
        }
        return text.toString();
    }

    private void stop() {
        if (process != null) {
            var stopped = process;
            process = null;
            try {
                input.close();
            } catch (IOException _) {
                // It is ending anyway.
            }
            stopped.destroy();
        }
    }

    @Override
    public synchronized void close() {
        stop();
    }
}
