package app.tessilla.assistant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.node.JsonNodeFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The messages sent to Claude, the oldest first, which the user can send again. Shared by the windows,
 * and kept after a restart in a file that only its owner can read, because they may name hosts and
 * paths. Thread-safe.
 */
final class History {

    /** Writes the file so that only its owner can read it. */
    interface Writer {
        void write(Path file, byte[] contents) throws IOException;
    }

    private static final Logger LOG = LoggerFactory.getLogger(History.class);
    static final int MAX_ENTRIES = 200;

    private final Path file;
    private final Writer writer;
    private final List<String> entries = new ArrayList<>();

    /** Only in memory. */
    History() {
        this(null, (_, _) -> { });
    }

    /** @param file where the messages are kept */
    History(Path file, Writer writer) {
        this.file = file;
        this.writer = writer;
        if (file != null && Files.exists(file)) {
            try {
                for (var entry : Json.MAPPER.readTree(Files.readString(file))) {
                    if (entry.isString() && !entry.asString().isBlank()) {
                        entries.add(entry.asString());
                    }
                }
                trim();
            } catch (IOException | JacksonException e) {
                LOG.warn("Could not read the messages sent to Claude", e);
            }
        }
    }

    /** Adds a text; writing it again moves it to the end instead of repeating it. */
    synchronized void add(String text) {
        if (text.isBlank()) {
            return;
        }
        entries.remove(text);
        entries.add(text);
        trim();
        save();
    }

    synchronized List<String> entries() {
        return List.copyOf(entries);
    }

    private void trim() {
        while (entries.size() > MAX_ENTRIES) {
            entries.removeFirst();
        }
    }

    private void save() {
        if (file == null) {
            return;
        }
        var array = JsonNodeFactory.instance.arrayNode();
        entries.forEach(array::add);
        try {
            writer.write(file, Json.MAPPER.writeValueAsBytes(array));
        } catch (IOException e) {
            LOG.warn("Could not save the messages sent to Claude", e);
        }
    }
}
