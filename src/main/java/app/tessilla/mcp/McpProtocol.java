package app.tessilla.mcp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static app.tessilla.i18n.Texts.tr;

/**
 * The Model Context Protocol, without its transport: reads JSON-RPC messages and answers them. Only
 * tools are offered. Thread-safe, as long as the tools are.
 */
public final class McpProtocol {

    private static final Logger LOG = LoggerFactory.getLogger(McpProtocol.class);

    /** The newest version first: it is offered when the client asks for one that is not known. */
    static final List<String> VERSIONS = List.of("2025-06-18", "2025-03-26", "2024-11-05");

    static final int PARSE_ERROR = -32700;
    static final int INVALID_REQUEST = -32600;
    static final int METHOD_NOT_FOUND = -32601;
    static final int INVALID_PARAMS = -32602;
    static final int INTERNAL_ERROR = -32603;

    static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final String version;
    private final String instructions;
    private final McpActivity activity;

    public McpProtocol(List<Tool> tools, String version, String instructions) {
        this(tools, version, instructions, new McpActivity(null));
    }

    public McpProtocol(List<Tool> tools, String version, String instructions, McpActivity activity) {
        tools.forEach(tool -> {
            if (this.tools.put(tool.name(), tool) != null) {
                throw new IllegalArgumentException("Repeated tool " + tool.name());
            }
        });
        this.version = version;
        this.instructions = instructions;
        this.activity = activity;
    }

    public McpActivity activity() {
        return activity;
    }

    /** Answers a message, a batch of messages or nothing, for notifications and answers. */
    public Optional<JsonNode> handle(JsonNode message) {
        if (message instanceof ArrayNode batch) {
            var answers = NODES.arrayNode();
            batch.forEach(item -> handleOne(item).ifPresent(answers::add));
            return answers.isEmpty() ? Optional.empty() : Optional.of(answers);
        }
        return handleOne(message).map(JsonNode.class::cast);
    }

    /** Like {@link #handle(JsonNode)}, for text that may not be JSON. */
    public Optional<JsonNode> handle(String text) {
        JsonNode message;
        try {
            message = JSON.readTree(text);
        } catch (RuntimeException e) {
            return Optional.of(error(NODES.nullNode(), PARSE_ERROR, "Not valid JSON"));
        }
        return handle(message);
    }

    private Optional<ObjectNode> handleOne(JsonNode message) {
        if (!(message instanceof ObjectNode request) || !"2.0".equals(request.path("jsonrpc").asString(""))) {
            return Optional.of(error(NODES.nullNode(), INVALID_REQUEST, "Not a JSON-RPC 2.0 message"));
        }
        var id = request.get("id");
        var method = request.path("method").asString("");
        if (method.isEmpty()) {
            // An answer to a request of the server, which never makes any.
            return Optional.empty();
        }
        if (id == null) {
            // Notifications, like "notifications/initialized", need no answer.
            return Optional.empty();
        }
        var params = request.path("params");
        try {
            return Optional.of(result(id, switch (method) {
                case "initialize" -> initialize(params);
                case "ping" -> NODES.objectNode();
                case "tools/list" -> listTools();
                case "tools/call" -> callTool(params);
                case "resources/list" -> NODES.objectNode().set("resources", NODES.arrayNode());
                case "prompts/list" -> NODES.objectNode().set("prompts", NODES.arrayNode());
                default -> throw new RpcError(METHOD_NOT_FOUND, "Unknown method " + method);
            }));
        } catch (RpcError e) {
            return Optional.of(error(id, e.code, e.getMessage()));
        } catch (RuntimeException e) {
            LOG.warn("MCP request {} failed", method, e);
            return Optional.of(error(id, INTERNAL_ERROR, String.valueOf(e.getMessage())));
        }
    }

    private ObjectNode initialize(JsonNode params) {
        var asked = params.path("protocolVersion").asString("");
        var result = NODES.objectNode();
        result.put("protocolVersion", VERSIONS.contains(asked) ? asked : VERSIONS.getFirst());
        result.putObject("capabilities").putObject("tools").put("listChanged", false);
        var info = result.putObject("serverInfo");
        info.put("name", "tessilla");
        info.put("title", "Tessilla");
        info.put("version", version);
        result.put("instructions", instructions);
        var client = params.path("clientInfo");
        activity.note(tr("mcp.clientConnected"),
                (client.path("name").asString("?") + " " + client.path("version").asString("")).strip(),
                false, result.path("protocolVersion").asString());
        return result;
    }

    private ObjectNode listTools() {
        var list = NODES.arrayNode();
        tools.values().forEach(tool -> {
            var item = list.addObject();
            item.put("name", tool.name());
            item.put("description", tool.description());
            item.set("inputSchema", tool.schema());
            var annotations = item.putObject("annotations");
            annotations.put("readOnlyHint", tool.readOnly());
            annotations.put("destructiveHint", tool.destructive());
        });
        return NODES.objectNode().set("tools", list);
    }

    private ObjectNode callTool(JsonNode params) {
        var name = params.path("name").asString("");
        var tool = tools.get(name);
        if (tool == null) {
            throw new RpcError(INVALID_PARAMS, "Unknown tool " + name);
        }
        var arguments = params.path("arguments");
        var given = arguments instanceof ObjectNode object ? object : NODES.objectNode();
        var call = activity.start(name, given);
        var result = run(tool, given);
        call.end(result.path("isError").asBoolean(), result.path("content").path(0).path("text").asString(""));
        return result;
    }

    private static ObjectNode run(Tool tool, ObjectNode given) {
        try {
            checkArguments(tool, given);
            return content(tool.handler().call(new Arguments(given)), false);
        } catch (ToolException e) {
            return content(e.getMessage(), true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return content("Interrupted", true);
        } catch (Exception e) {
            LOG.debug("Tool {} failed", tool.name(), e);
            return content(describe(e), true);
        }
    }

    /** Refuses unknown and missing arguments, which would otherwise be silently ignored. */
    private static void checkArguments(Tool tool, ObjectNode given) throws ToolException {
        var properties = tool.schema().path("properties");
        for (var name : given.propertyNames()) {
            if (!properties.has(name)) {
                throw new ToolException("Unknown argument: " + name);
            }
        }
        for (var required : tool.schema().path("required")) {
            var value = given.get(required.asString());
            if (value == null || value.isNull()) {
                throw new ToolException("Missing argument: " + required.asString());
            }
        }
    }

    private static String describe(Exception e) {
        var message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private static ObjectNode content(String text, boolean isError) {
        var result = NODES.objectNode();
        var item = result.putArray("content").addObject();
        item.put("type", "text");
        item.put("text", text);
        result.put("isError", isError);
        return result;
    }

    private static ObjectNode result(JsonNode id, JsonNode value) {
        var answer = NODES.objectNode();
        answer.put("jsonrpc", "2.0");
        answer.set("id", id);
        answer.set("result", value);
        return answer;
    }

    static ObjectNode error(JsonNode id, int code, String message) {
        var answer = NODES.objectNode();
        answer.put("jsonrpc", "2.0");
        answer.set("id", id);
        var error = answer.putObject("error");
        error.put("code", code);
        error.put("message", message);
        return answer;
    }

    private static final class RpcError extends RuntimeException {

        private final int code;

        private RpcError(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    /** The arguments of a call, with their checks. */
    public static final class Arguments {

        private final ObjectNode values;

        Arguments(ObjectNode values) {
            this.values = values;
        }

        public String text(String name) throws ToolException {
            var value = values.get(name);
            if (value == null || !value.isString()) {
                throw new ToolException("The argument " + name + " must be a string");
            }
            return value.asString();
        }

        public String text(String name, String fallback) throws ToolException {
            return has(name) ? text(name) : fallback;
        }

        public int number(String name, int fallback, int min, int max) throws ToolException {
            if (!has(name)) {
                return fallback;
            }
            var value = values.get(name);
            if (!value.isIntegralNumber() || !value.canConvertToInt()) {
                throw new ToolException("The argument " + name + " must be an integer");
            }
            int number = value.asInt();
            if (number < min || number > max) {
                throw new ToolException("The argument " + name + " must be between " + min + " and " + max);
            }
            return number;
        }

        public boolean flag(String name, boolean fallback) throws ToolException {
            if (!has(name)) {
                return fallback;
            }
            var value = values.get(name);
            if (!value.isBoolean()) {
                throw new ToolException("The argument " + name + " must be true or false");
            }
            return value.asBoolean();
        }

        public boolean has(String name) {
            var value = values.get(name);
            return value != null && !value.isNull();
        }
    }
}
