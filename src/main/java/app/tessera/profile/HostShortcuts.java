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
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The hosts opened last and the favorite ones, shown first in the list of the hosts. They are kept
 * apart from the hosts, so that older versions can still read those. Use on one thread only.
 */
public final class HostShortcuts {

    /** How many recent hosts the list shows. */
    public static final int RECENT_SHOWN = 5;
    /** More than are shown, so that deleting a host does not leave the list shorter. */
    private static final int RECENT_KEPT = 20;
    private static final Logger LOG = LoggerFactory.getLogger(HostShortcuts.class);
    private static final int VERSION = 1;
    private static final long MAX_FILE_BYTES = 1024 * 1024;

    private record Contents(int version, List<UUID> hosts) {
    }

    private final JsonMapper json = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();
    private final Path recentFile;
    private final Path favoritesFile;
    /** The most recent first. */
    private List<UUID> recent;
    private Set<UUID> favorites;

    /**
     * @param recentFile    the hosts opened last. A damaged file is replaced, as it only saves time
     * @param favoritesFile the favorite hosts, chosen one by one. A damaged file is kept as a copy
     *                      ending in {@code .damaged}, and the favorites start empty
     */
    public HostShortcuts(Path recentFile, Path favoritesFile) {
        this.recentFile = recentFile;
        this.favoritesFile = favoritesFile;
        recent = load(recentFile, false);
        favorites = new LinkedHashSet<>(load(favoritesFile, true));
    }

    /** Recent hosts in the state directory, favorites in the configuration directory. */
    public static HostShortcuts ofUser() {
        return new HostShortcuts(UserDirectories.state().resolve("recent-hosts.json"),
                UserDirectories.config().resolve("favorite-hosts.json"));
    }

    /** The saved hosts opened last, the most recent first. */
    public List<HostProfile> recent(List<HostProfile> hosts) {
        var byId = hosts.stream().collect(Collectors.toMap(HostProfile::id, Function.identity()));
        return recent.stream().map(byId::get).filter(host -> host != null).limit(RECENT_SHOWN).toList();
    }

    /** The favorite hosts, in the order of the list. */
    public List<HostProfile> favorites(List<HostProfile> hosts) {
        return hosts.stream().filter(host -> favorites.contains(host.id())).toList();
    }

    public boolean isFavorite(UUID id) {
        return favorites.contains(id);
    }

    /**
     * Puts the hosts first, in the given order. A failed save is only logged.
     *
     * @param existing the saved hosts; the ones that no longer exist are forgotten
     */
    public void opened(List<HostProfile> hosts, Collection<HostProfile> existing) {
        var changed = new LinkedHashSet<UUID>();
        hosts.forEach(host -> changed.add(host.id()));
        changed.addAll(recent);
        var ids = ids(existing);
        var kept = changed.stream().filter(ids::contains).limit(RECENT_KEPT).toList();
        if (kept.equals(recent)) {
            return;
        }
        recent = kept;
        try {
            save(recentFile, kept);
        } catch (IOException e) {
            LOG.warn("Could not save the recent hosts: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Adds a host to the favorites or removes it. If the file cannot be saved, nothing changes.
     *
     * @param existing the saved hosts; the ones that no longer exist are forgotten
     */
    public void setFavorite(UUID id, boolean favorite, Collection<HostProfile> existing) throws IOException {
        var changed = new LinkedHashSet<>(favorites);
        if (favorite) {
            changed.add(id);
        } else {
            changed.remove(id);
        }
        changed.retainAll(ids(existing));
        if (changed.equals(favorites)) {
            return;
        }
        save(favoritesFile, List.copyOf(changed));
        favorites = changed;
    }

    private static Set<UUID> ids(Collection<HostProfile> hosts) {
        return hosts.stream().map(HostProfile::id).collect(Collectors.toCollection(HashSet::new));
    }

    private List<UUID> load(Path file, boolean keepDamaged) {
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                throw new IOException("File too large");
            }
            var contents = json.readValue(Files.readAllBytes(file), Contents.class);
            if (contents == null || contents.version() != VERSION || contents.hosts() == null
                    || contents.hosts().stream().anyMatch(id -> id == null)) {
                throw new IOException("Unsupported version or contents");
            }
            return List.copyOf(new LinkedHashSet<>(contents.hosts()));
        } catch (IOException | JacksonException e) {
            LOG.warn("Ignoring {}: {}", file.getFileName(), e.getClass().getSimpleName());
            if (keepDamaged) {
                keep(file);
            }
            return List.of();
        }
    }

    /** The next save would replace the file. */
    private static void keep(Path file) {
        try {
            Files.copy(file, file.resolveSibling(file.getFileName() + ".damaged"),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOG.warn("Could not keep a copy of {}: {}", file.getFileName(), e.getClass().getSimpleName());
        }
    }

    private void save(Path file, List<UUID> ids) throws IOException {
        PrivateFile.replace(file, json.writeValueAsBytes(new Contents(VERSION, new ArrayList<>(ids))));
    }
}
