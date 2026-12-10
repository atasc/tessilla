package app.tessilla.profile;

import app.tessilla.storage.JsonStateFile;
import app.tessilla.storage.UserDirectories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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

    private final JsonStateFile<Contents> state;
    private final Set<String> collapsed = new TreeSet<>();

    public CollapsedGroups(Path file) {
        state = new JsonStateFile<>(file, Contents.class, MAX_FILE_BYTES, LOG, "the collapsed groups");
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
        state.read(contents -> contents.version() == VERSION && contents.collapsed() != null
                        && contents.collapsed().stream().noneMatch(group -> group == null))
                .ifPresent(contents -> contents.collapsed().forEach(group -> collapsed.add(key(group))));
    }

    private void save() {
        state.write(new Contents(VERSION, List.copyOf(collapsed)));
    }
}
