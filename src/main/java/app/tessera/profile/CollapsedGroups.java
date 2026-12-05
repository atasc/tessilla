package app.tessera.profile;

import app.tessera.storage.PrivateFile;
import app.tessera.storage.UserDirectories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Groups of hosts that the user collapsed. As in the list of the hosts, upper and lower case are the
 * same. This only changes what the list shows, so a damaged file is ignored and replaced, and a
 * failed save is forgotten when the process ends. Use on one thread only.
 */
public final class CollapsedGroups {

    private static final Logger LOG = LoggerFactory.getLogger(CollapsedGroups.class);
    private static final int VERSION = 1;
    private static final long MAX_FILE_BYTES = 1024 * 1024;

    private record Contents(int version, List<String> collapsed) {
    }

    private final JsonMapper json = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();
    private final Path file;
    private final Set<String> collapsed = new TreeSet<>();

    public CollapsedGroups(Path file) {
        this.file = file;
        load();
    }

    /** File in the user's state directory. */
    public static Path defaultFile() {
        return UserDirectories.state().resolve("host-groups.json");
    }

    public boolean contains(String group) {
        return collapsed.contains(key(group));
    }

    /** @param existing groups that still exist; the others are forgotten */
    public void set(String group, boolean collapse, Collection<String> existing) {
        boolean changed = collapse ? collapsed.add(key(group)) : collapsed.remove(key(group));
        if (changed) {
            collapsed.retainAll(existing.stream().map(CollapsedGroups::key).collect(Collectors.toSet()));
            save();
        }
    }

    private static String key(String group) {
        return group.toLowerCase(Locale.ROOT);
    }

    private void load() {
        if (!Files.exists(file)) {
            return;
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                throw new IOException("File too large");
            }
            var contents = json.readValue(Files.readAllBytes(file), Contents.class);
            if (contents == null || contents.version() != VERSION || contents.collapsed() == null
                    || contents.collapsed().stream().anyMatch(group -> group == null)) {
                throw new IOException("Unsupported version or contents");
            }
            contents.collapsed().forEach(group -> collapsed.add(key(group)));
        } catch (IOException | JacksonException e) {
            LOG.warn("Ignoring the collapsed groups: {}", e.getClass().getSimpleName());
        }
    }

    private void save() {
        try {
            PrivateFile.replace(file, json.writeValueAsBytes(new Contents(VERSION, List.copyOf(collapsed))));
        } catch (IOException | JacksonException e) {
            LOG.warn("Could not save the collapsed groups: {}", e.getClass().getSimpleName());
        }
    }
}
