package app.tessilla.profile;

import app.tessilla.storage.PrivateFile;
import app.tessilla.storage.UserDirectories;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static app.tessilla.i18n.Texts.tr;

/**
 * Saved hosts. Each change is written to disk before it becomes visible, so a failed save changes
 * nothing. Use on one thread only.
 */
public final class ProfileStore {

    private static final int VERSION = 1;
    /** In every language, because the copy could have been made with another one. */
    private static final Pattern COPY_SUFFIX = Pattern.compile("(?<=\\S) \\((copia|copy)( \\d+)?\\)$");
    private static final Comparator<HostProfile> ORDER = Comparator
            .comparing(HostProfile::group, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(HostProfile::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(HostProfile::id);

    private record Contents(int version, List<HostProfile> hosts) {
    }

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private final Path file;
    private List<HostProfile> hosts;
    private Runnable onChange = () -> { };

    private ProfileStore(Path file) {
        this.file = file;
    }

    /** File in the user's configuration directory. */
    public static Path defaultFile() {
        return UserDirectories.config().resolve("profiles.json");
    }

    /** Opens the store. Fails, without touching the file, if its contents cannot be understood. */
    public static ProfileStore open(Path file) throws IOException {
        var store = new ProfileStore(file);
        store.hosts = store.read();
        return store;
    }

    /** Sets what to call after each change is saved. */
    public void setOnChange(Runnable action) {
        onChange = action;
    }

    public List<HostProfile> hosts() {
        return hosts;
    }

    public Optional<HostProfile> find(UUID id) {
        return hosts.stream().filter(host -> host.id().equals(id)).findFirst();
    }

    /** Adds a host, or replaces the one with the same ID. */
    public void save(HostProfile profile) throws IOException {
        var changed = new ArrayList<>(hosts);
        changed.removeIf(host -> host.id().equals(profile.id()));
        changed.add(profile);
        replace(changed);
    }

    /** Adds several hosts, or none of them if one is not valid. */
    public void addAll(List<HostProfile> profiles) throws IOException {
        var changed = new ArrayList<>(hosts);
        changed.addAll(profiles);
        replace(changed);
    }

    /**
     * Adds hosts that keep their IDs, or none of them if the result is not valid.
     *
     * @param replace whether to replace the saved hosts with the same IDs, instead of keeping them
     * @return how many hosts were added or replaced
     */
    public int merge(List<HostProfile> profiles, boolean replace) throws IOException {
        var chosen = toMerge(profiles, replace);
        if (!chosen.isEmpty()) {
            replace(merged(chosen));
        }
        return chosen.size();
    }

    /** Fails if {@link #merge} would, without changing anything. */
    public void checkMerge(List<HostProfile> profiles, boolean replace) {
        validate(merged(toMerge(profiles, replace)));
    }

    private List<HostProfile> toMerge(List<HostProfile> profiles, boolean replace) {
        return profiles.stream().filter(profile -> replace || find(profile.id()).isEmpty()).toList();
    }

    private List<HostProfile> merged(List<HostProfile> chosen) {
        var ids = chosen.stream().map(HostProfile::id).collect(Collectors.toSet());
        var result = new ArrayList<>(chosen);
        hosts.stream().filter(host -> !ids.contains(host.id())).forEach(result::add);
        return result;
    }

    /** Returns a copy of a host with a name that is not used yet. The copy is not saved. */
    public HostProfile duplicate(HostProfile profile) {
        return profile.copy(copyName(profile.name(), hosts.stream().map(HostProfile::name).toList()));
    }

    /** The name of a copy, such as "web (copia)", that is not among {@code used}, whatever the case. */
    public static String copyName(String original, java.util.Collection<String> used) {
        var names = used.stream().map(name -> name.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        // Copying a copy must not repeat the suffix.
        var base = COPY_SUFFIX.matcher(original).replaceFirst("");
        var name = tr("profileStore.copy", base);
        for (int i = 2; names.contains(name.toLowerCase(Locale.ROOT)); i++) {
            name = tr("profileStore.copyNumber", base, i);
        }
        return name;
    }

    /** Removes a host, unless other hosts go through it. */
    public void delete(UUID id) throws IOException {
        deleteAll(Set.of(id));
    }

    /** Removes several hosts, or none of them if one of the hosts that stay goes through them. */
    public void deleteAll(Set<UUID> ids) throws IOException {
        var staying = hosts.stream().filter(host -> !ids.contains(host.id())).toList();
        var problems = new ArrayList<String>();
        for (var host : hosts) {
            var users = staying.stream().filter(other -> host.id().equals(other.jump())).map(HostProfile::name)
                    .collect(Collectors.joining(", "));
            if (ids.contains(host.id()) && !users.isEmpty()) {
                problems.add(ids.size() == 1 ? tr("profileStore.usedAsJump", users)
                        : tr("profileStore.namedUsedAsJump", host.name(), users));
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join("\n", problems));
        }
        replace(staying);
    }

    /** Hosts that use a credential. */
    public List<HostProfile> usersOf(UUID credential) {
        return hosts.stream().filter(host -> credential.equals(host.credential())).toList();
    }

    private void replace(List<HostProfile> changed) throws IOException {
        var sorted = changed.stream().sorted(ORDER).toList();
        validate(sorted);
        PrivateFile.replace(file, format(sorted));
        hosts = sorted;
        onChange.run();
    }

    /** The hosts as they are saved. */
    public static byte[] format(List<HostProfile> hosts) {
        return JSON.writeValueAsBytes(new Contents(VERSION, hosts));
    }

    private static void validate(List<HostProfile> hosts) {
        var ids = new HashSet<UUID>();
        if (!hosts.stream().map(HostProfile::id).allMatch(ids::add)) {
            throw new IllegalArgumentException(tr("profileStore.sameId"));
        }
        for (var host : hosts) {
            if (host.jump() == null) {
                continue;
            }
            var jump = hosts.stream().filter(other -> other.id().equals(host.jump())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            tr("profileStore.noJump", host.name())));
            if (jump.jump() != null) {
                throw new IllegalArgumentException(tr("profileStore.oneJump", jump.name(), host.name()));
            }
        }
    }

    private List<HostProfile> read() throws IOException {
        if (!Files.exists(file)) {
            return List.of();
        }
        return parse(Files.readAllBytes(file), file);
    }

    /** @param source file that contains the hosts, for the messages */
    public static List<HostProfile> parse(byte[] text, Path source) throws IOException {
        try {
            var contents = JSON.readValue(text, Contents.class);
            if (contents == null || contents.version() != VERSION || contents.hosts() == null) {
                throw new IOException(tr("profileStore.version", source));
            }
            validate(contents.hosts());
            return contents.hosts().stream().sorted(ORDER).toList();
        } catch (JacksonException | IllegalArgumentException | NullPointerException e) {
            throw new IOException(tr("profileStore.invalid", source), e);
        }
    }
}
