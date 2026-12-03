package app.tessera.mcp;

import app.tessera.storage.PrivateFile;
import app.tessera.storage.UserDirectories;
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
 * The messages that the user sent to Claude, the oldest first, so they can be sent again with
 * changes. Shared by the windows, and kept after a restart in a file that only its owner can read,
 * because messages may name hosts and paths. Thread-safe.
 */
public final class ChatHistory {

    private static final Logger LOG = LoggerFactory.getLogger(ChatHistory.class);
    static final int MAX_ENTRIES = 200;

    private final Path file;
    private final List<String> entries = new ArrayList<>();

    /** @param file where the messages are kept, or null to keep them only in memory */
    public ChatHistory(Path file) {
        this.file = file;
        if (file != null && Files.exists(file)) {
            try {
                for (var entry : McpProtocol.JSON.readTree(Files.readString(file))) {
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

    public static Path defaultFile() {
        return UserDirectories.state().resolve("claude-history.json");
    }

    /** Adds a message; sending it again moves it to the end instead of repeating it. */
    public synchronized void add(String text) {
        if (text.isBlank()) {
            return;
        }
        entries.remove(text);
        entries.add(text);
        trim();
        save();
    }

    public synchronized List<String> entries() {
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
            PrivateFile.replace(file, McpProtocol.JSON.writeValueAsBytes(array));
        } catch (IOException e) {
            LOG.warn("Could not save the messages sent to Claude", e);
        }
    }
}
