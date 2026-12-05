package app.tessera.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Texts that the user wrote and can use again, the oldest first: the messages sent to Claude, the
 * commands run in every terminal. Shared by the windows, and kept after a restart in a file that
 * only its owner can read, because they may name hosts and paths. Thread-safe.
 */
public final class TextHistory {

    private static final Logger LOG = LoggerFactory.getLogger(TextHistory.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    static final int MAX_ENTRIES = 200;

    private final Path file;
    private final String what;
    private final List<String> entries = new ArrayList<>();

    /**
     * @param file where the texts are kept, or null to keep them only in memory
     * @param what what they are, for the messages in the log
     */
    public TextHistory(Path file, String what) {
        this.file = file;
        this.what = what;
        if (file != null && Files.exists(file)) {
            try {
                for (var entry : JSON.readTree(Files.readString(file))) {
                    if (entry.isString() && !entry.asString().isBlank()) {
                        entries.add(entry.asString());
                    }
                }
                trim();
            } catch (IOException | JacksonException e) {
                LOG.warn("Could not read {}", what, e);
            }
        }
    }

    /** The messages sent to Claude. */
    public static TextHistory forClaude() {
        return new TextHistory(UserDirectories.state().resolve("claude-history.json"),
                "the messages sent to Claude");
    }

    /** The commands run in every terminal of a tab. */
    public static TextHistory forCommands() {
        return new TextHistory(UserDirectories.state().resolve("command-history.json"),
                "the commands run in every terminal");
    }

    /** Adds a text; writing it again moves it to the end instead of repeating it. */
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
            PrivateFile.replace(file, JSON.writeValueAsBytes(array));
        } catch (IOException e) {
            LOG.warn("Could not save {}", what, e);
        }
    }
}
