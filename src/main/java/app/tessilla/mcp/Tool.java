package app.tessilla.mcp;

import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/**
 * Something that a client of the Model Context Protocol can call.
 *
 * @param schema      JSON schema of the arguments
 * @param readOnly    whether it never changes anything
 * @param destructive whether it can delete or replace something
 */
public record Tool(String name, String description, ObjectNode schema, boolean readOnly, boolean destructive,
                   Handler handler) {

    /** Returns the text for the client, or throws {@link ToolException} with a message for it. */
    @FunctionalInterface
    public interface Handler {
        String call(McpProtocol.Arguments arguments) throws Exception;
    }

    public static Builder named(String name, String description) {
        return new Builder(name, description);
    }

    /** Collects the arguments, then the kind of tool. */
    public static final class Builder {

        private final String name;
        private final String description;
        private final ObjectNode properties = JsonNodeFactory.instance.objectNode();
        private final List<String> required = new ArrayList<>();

        private Builder(String name, String description) {
            this.name = name;
            this.description = description;
        }

        public Builder text(String argument, String description, boolean needed) {
            return add(argument, "string", description, needed);
        }

        public Builder number(String argument, String description) {
            return add(argument, "integer", description, false);
        }

        public Builder flag(String argument, String description) {
            return add(argument, "boolean", description, false);
        }

        public Builder choice(String argument, String description, List<String> values) {
            add(argument, "string", description, false);
            var allowed = ((ObjectNode) properties.get(argument)).putArray("enum");
            values.forEach(allowed::add);
            return this;
        }

        private Builder add(String argument, String type, String description, boolean needed) {
            var property = properties.putObject(argument);
            property.put("type", type);
            property.put("description", description);
            if (needed) {
                required.add(argument);
            }
            return this;
        }

        public Tool reading(Handler handler) {
            return build(true, false, handler);
        }

        public Tool changing(Handler handler) {
            return build(false, false, handler);
        }

        public Tool destructive(Handler handler) {
            return build(false, true, handler);
        }

        private Tool build(boolean readOnly, boolean destructive, Handler handler) {
            var schema = JsonNodeFactory.instance.objectNode();
            schema.put("type", "object");
            schema.set("properties", properties);
            var list = schema.putArray("required");
            required.forEach(list::add);
            schema.put("additionalProperties", false);
            return new Tool(name, description, schema, readOnly, destructive, handler);
        }
    }
}
