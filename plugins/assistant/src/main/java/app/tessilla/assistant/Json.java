package app.tessilla.assistant;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.Set;
import java.util.StringJoiner;

/** JSON, and short descriptions of what Claude passes to the tools, as the activity of Tessilla shows them. */
final class Json {

    static final JsonMapper MAPPER = JsonMapper.builder().build();

    /** Shown by their length: they can be whole files. */
    private static final Set<String> CONTENTS = Set.of("content", "old_text", "new_text", "stdin");
    private static final int MAX_VALUE = 160;

    private Json() {
    }

    /** The arguments of a tool on one line, like {@code host="web 1" path=/etc}. */
    static String describe(JsonNode arguments) {
        if (!(arguments instanceof ObjectNode object)) {
            return "";
        }
        var text = new StringJoiner(" ");
        for (var name : object.propertyNames()) {
            var value = object.get(name);
            String shown;
            if (value.isString() && CONTENTS.contains(name)) {
                shown = "(" + value.asString().length() + " chars)";
            } else if (value.isString()) {
                shown = quote(shorten(value.asString(), MAX_VALUE));
            } else {
                shown = shorten(value.toString(), MAX_VALUE);
            }
            text.add(name + "=" + shown);
        }
        return text.toString();
    }

    static String oneLine(String text) {
        return text.strip().replace("\r\n", "\n").replace("\n", " ⏎ ").replace("\r", " ").replace("\t", " ");
    }

    private static String quote(String value) {
        return value.isEmpty() || value.chars().anyMatch(c -> c == ' ' || c == '"' || c == '\n' || c == '\t')
                ? '"' + oneLine(value).replace("\"", "\\\"") + '"'
                : value;
    }

    private static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
