package app.tessilla.importing;

import app.tessilla.settings.TerminalColors;
import app.tessilla.ssh.AuthMethod;
import app.tessilla.ssh.PortForward;
import app.tessilla.ssh.SshHost;
import app.tessilla.vault.Secret;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static app.tessilla.i18n.Texts.tr;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * The configuration of Tabby. Everything in it is treated as data that is not trusted. Passwords
 * are only returned in {@link Secret}, and the passphrase of the vault is never kept.
 */
public final class TabbyConfig {

    private static final int MAX_FILE_BYTES = 10 * 1024 * 1024;
    private static final int MAX_ALIASES = 50;
    private static final String DEFAULT_GROUP = "Tabby";
    private static final String DEFAULT_USER = "root";
    private static final String SSH = "ssh";
    private static final String COLORS = "terminalColorScheme";
    private static final String FILE_PREFIX = "file://";
    private static final List<String> PROXIES = List.of("proxyCommand", "socksProxyHost", "httpProxyHost");

    /** A password saved by Tabby. A missing port or an empty host means any. */
    private record SavedPassword(String user, String host, Integer port, Secret password) {
    }

    /** The profile cannot be represented, so it must be left out. */
    private static final class Unsupported extends Exception {

        private Unsupported(String reason) {
            super(reason);
        }
    }

    private final Map<?, ?> contents;

    private TabbyConfig(Map<?, ?> contents) {
        this.contents = contents;
    }

    /** Usual file on Linux. */
    public static Path defaultFile(Path home) {
        return home.resolve(".config/tabby/config.yaml");
    }

    public static TabbyConfig load(Path file) throws IOException {
        if (Files.size(file) > MAX_FILE_BYTES) {
            throw new IOException(tr("tabbyConfig.tooLarge"));
        }
        // Only plain data is created. The limits stop small files that would expand to huge ones.
        var settings = LoadSettings.builder()
                .setMaxAliasesForCollections(MAX_ALIASES)
                .setAllowRecursiveKeys(false)
                .setCodePointLimit(MAX_FILE_BYTES)
                .build();
        try {
            if (new Load(settings).loadFromString(new String(Files.readAllBytes(file), UTF_8)) instanceof Map<?, ?> map) {
                return new TabbyConfig(map);
            }
        } catch (YamlEngineException | ClassCastException | StackOverflowError _) {
            // The message could quote a password, so it is not kept.
        }
        throw new IOException(tr("tabbyConfig.invalid"));
    }

    /** Whether the profiles themselves are encrypted, so a passphrase is needed to read them. */
    public boolean isEncrypted() {
        return Boolean.TRUE.equals(contents.get("encrypted"));
    }

    /** Whether there may be saved passwords, which can be read with a passphrase. */
    public boolean hasVault() {
        return contents.get("vault") instanceof Map<?, ?>;
    }

    /**
     * Reads the SSH profiles. It is slow with a passphrase.
     *
     * @param passphrase passphrase of the vault; without it, the saved passwords are left out
     */
    public ImportResult read(Optional<String> passphrase, String localUser) throws IOException {
        if (isEncrypted() && passphrase.isEmpty()) {
            throw new IOException(tr("tabbyConfig.encrypted"));
        }
        Map<?, ?> vault = passphrase.isPresent() && contents.get("vault") instanceof Map<?, ?> stored
                ? TabbyVault.decrypt(stored, passphrase.get())
                : Map.of();
        var config = isEncrypted() ? map(vault.get("config")) : contents;
        return new Reader(config, passwords(vault), localUser).read();
    }

    private static List<SavedPassword> passwords(Map<?, ?> vault) {
        var passwords = new ArrayList<SavedPassword>();
        for (var item : list(vault.get("secrets"))) {
            var secret = map(item);
            var key = map(secret.get("key"));
            if ("ssh:password".equals(secret.get("type")) && secret.get("value") instanceof String value
                    && !value.isEmpty()) {
                passwords.add(new SavedPassword(text(key.get("user")), text(key.get("host")),
                        key.get("port") instanceof Number port ? port.intValue() : null, new Secret(value)));
            }
        }
        return passwords;
    }

    private static Map<?, ?> map(Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static String text(Object value) {
        return value instanceof String || value instanceof Number ? value.toString().strip() : "";
    }

    /** Reads one configuration. */
    private static final class Reader {

        private final Map<?, ?> config;
        private final List<SavedPassword> passwords;
        private final String localUser;
        private final Map<String, Map<?, ?>> groups = new HashMap<>();
        private final Set<String> warnings = new LinkedHashSet<>();

        private Reader(Map<?, ?> config, List<SavedPassword> passwords, String localUser) {
            this.config = config;
            this.passwords = passwords;
            this.localUser = localUser;
            list(config.get("groups")).forEach(item -> groups.put(text(map(item).get("id")), map(item)));
        }

        private ImportResult read() {
            var hosts = new LinkedHashMap<String, ImportedHost>();
            int others = 0;
            int number = 0;
            for (var item : list(config.get("profiles"))) {
                var profile = map(item);
                number++;
                if (!SSH.equals(profile.get("type"))) {
                    others++;
                    continue;
                }
                if (Boolean.TRUE.equals(profile.get("isTemplate"))) {
                    continue;
                }
                // Profiles without an identifier cannot be jump hosts, but they can be imported.
                var id = text(profile.get("id"));
                var key = id.isEmpty() || hosts.containsKey(id) ? "#" + number : id;
                var name = text(profile.get("name"));
                try {
                    hosts.put(key, host(key, name, profile));
                } catch (Unsupported | IllegalArgumentException e) {
                    warnings.add(name.isEmpty() ? tr("tabbyConfig.unnamedNotImported", e.getMessage())
                            : tr("tabbyConfig.notImported", name, e.getMessage()));
                }
            }
            if (others > 0) {
                warnings.add(tr("tabbyConfig.notSsh", others));
            }
            if (!list(map(config.get("ssh")).get("connections")).isEmpty()) {
                warnings.add(tr("tabbyConfig.oldVersion"));
            }
            removeUnusable(hosts);
            return new ImportResult(List.copyOf(hosts.values()), List.copyOf(warnings));
        }

        /** Tessilla supports one jump host, and a host must never be reached without its own. */
        private void removeUnusable(Map<String, ImportedHost> hosts) {
            boolean removed;
            do {
                var unusable = hosts.values().stream().filter(host -> !host.jumpKey().isEmpty()).filter(host -> {
                    var jump = hosts.get(host.jumpKey());
                    return jump == null || jump == host || !jump.jumpKey().isEmpty();
                }).toList();
                unusable.forEach(host -> {
                    hosts.remove(host.key());
                    warnings.add(tr("tabbyConfig.jumpUnusable", host.name()));
                });
                removed = !unusable.isEmpty();
            } while (removed);
        }

        private ImportedHost host(String key, String name, Map<?, ?> profile) throws Unsupported {
            var options = options(profile);
            for (var proxy : PROXIES) {
                if (!text(options.get(proxy)).isEmpty()) {
                    throw new Unsupported(tr("tabbyConfig.proxy"));
                }
            }
            var notes = new ArrayList<String>();
            var address = text(options.get("host"));
            int port = port(options.get("port"));
            var user = user(options, notes);
            var keyFile = keyFile(options, address, user, notes);
            var auth = auth(options, keyFile, notes);
            if (Boolean.TRUE.equals(options.get("agentForward"))) {
                notes.add(tr("tabbyConfig.agentForwarding"));
            }
            if (Boolean.TRUE.equals(options.get("x11"))) {
                notes.add(tr("tabbyConfig.x11"));
            }
            if (!list(options.get("scripts")).isEmpty()) {
                notes.add(tr("tabbyConfig.scripts"));
            }
            // Checks the address, the port and the user.
            var checked = new SshHost(address, port, user, AuthMethod.AUTO, Optional.empty());
            return new ImportedHost(key, name.isEmpty() ? checked.address() : name, group(text(profile.get("group"))),
                    address, port, user, auth, keyFile, text(options.get("jumpHost")), forwards(options, notes),
                    !Boolean.FALSE.equals(options.get("reuseSession")),
                    password(options, address, port, user, auth, keyFile, notes), colors(profile, notes), notes);
        }

        /** The most specific value wins: the profile, then its own group, then all the SSH profiles. */
        private Map<String, Object> options(Map<?, ?> profile) {
            var result = new HashMap<String, Object>();
            for (var source : sources(profile)) {
                map(source.get("options")).forEach((name, value) -> result.put(String.valueOf(name), value));
            }
            return result;
        }

        /** Where the values of a profile come from. The last ones are the most specific. */
        private List<Map<?, ?>> sources(Map<?, ?> profile) {
            var group = groups.getOrDefault(text(profile.get("group")), Map.of());
            return List.of(
                    map(map(config.get("profileDefaults")).get(SSH)),
                    map(map(group.get("defaults")).get(SSH)),
                    profile);
        }

        private Optional<TerminalColors> colors(Map<?, ?> profile, List<String> notes) {
            // An empty value is also a choice: it means no scheme, whatever the group has.
            var value = sources(profile).reversed().stream()
                    .filter(source -> source.containsKey(COLORS)).findFirst().map(source -> source.get(COLORS));
            if (value.isEmpty()) {
                return Optional.empty();
            }
            var scheme = map(value.get());
            var name = text(scheme.get("name"));
            try {
                return Optional.of(new TerminalColors(name.isEmpty() ? tr("tabbyConfig.unnamedColors") : name,
                        text(scheme.get("foreground")), text(scheme.get("background")), text(scheme.get("cursor")),
                        list(scheme.get("colors")).stream().map(TabbyConfig::text).toList()));
            } catch (IllegalArgumentException _) {
                notes.add(tr("tabbyConfig.badColors"));
                return Optional.empty();
            }
        }

        private static int port(Object value) throws Unsupported {
            if (text(value).isEmpty()) {
                return SshHost.DEFAULT_PORT;
            }
            try {
                return Integer.parseInt(text(value));
            } catch (NumberFormatException _) {
                throw new Unsupported(tr("tabbyConfig.badPort"));
            }
        }

        private String user(Map<String, Object> options, List<String> notes) throws Unsupported {
            if (!options.containsKey("user")) {
                return DEFAULT_USER;
            }
            var user = text(options.get("user"));
            if (user.startsWith("$")) {
                throw new Unsupported(tr("tabbyConfig.userVariable"));
            }
            if (user.isEmpty()) {
                notes.add(tr("tabbyConfig.localUser", localUser));
                return localUser;
            }
            return user;
        }

        private static String keyFile(Map<String, Object> options, String address, String user, List<String> notes) {
            var usable = new ArrayList<String>();
            for (var item : list(options.get("privateKeys"))) {
                var file = text(item).replace("%h", address).replace("%r", user);
                var path = file.startsWith(FILE_PREFIX) ? file.substring(FILE_PREFIX.length()) : file;
                if (path.startsWith("/") || path.startsWith("~/")) {
                    usable.add(path);
                } else if (!path.isEmpty()) {
                    notes.add(tr("tabbyConfig.keyNotFile"));
                }
            }
            if (usable.size() > 1) {
                notes.add(tr("tabbyConfig.firstKey", usable.size()));
            }
            return usable.isEmpty() ? "" : usable.getFirst();
        }

        private static AuthMethod auth(Map<String, Object> options, String keyFile, List<String> notes) {
            return switch (text(options.get("auth"))) {
                case "password" -> AuthMethod.PASSWORD;
                case "agent" -> AuthMethod.AGENT;
                case "keyboardInteractive" -> AuthMethod.KEYBOARD_INTERACTIVE;
                case "publicKey" -> {
                    if (keyFile.isEmpty()) {
                        notes.add(tr("tabbyConfig.noKey"));
                        yield AuthMethod.AUTO;
                    }
                    yield AuthMethod.KEY;
                }
                default -> AuthMethod.AUTO;
            };
        }

        /** A saved password replaces the way to log in, so it is used only if that does not change it. */
        private Optional<Secret> password(Map<String, Object> options, String address, int port, String user,
                                          AuthMethod auth, String keyFile, List<String> notes) {
            var found = options.get("password") instanceof String own && !own.isEmpty()
                    ? Optional.of(new Secret(own))
                    : saved(user, address, port).or(() -> saved(user, "", port));
            if (found.isEmpty()) {
                return found;
            }
            if (auth == AuthMethod.PASSWORD || auth == AuthMethod.AUTO && keyFile.isEmpty()) {
                return found;
            }
            notes.add(tr("tabbyConfig.passwordSkipped"));
            return Optional.empty();
        }

        private Optional<Secret> saved(String user, String host, int port) {
            return passwords.stream()
                    .filter(saved -> saved.user().equals(user) && saved.host().equals(host)
                            && (saved.port() == null || saved.port() == port))
                    .map(SavedPassword::password)
                    .findFirst();
        }

        private static List<PortForward> forwards(Map<String, Object> options, List<String> notes) {
            var forwards = new LinkedHashSet<PortForward>();
            for (var item : list(options.get("forwardedPorts"))) {
                var forward = map(item);
                try {
                    var kind = switch (text(forward.get("type"))) {
                        case "Local" -> PortForward.Kind.LOCAL;
                        case "Remote" -> PortForward.Kind.REMOTE;
                        case "Dynamic" -> PortForward.Kind.DYNAMIC;
                        default -> throw new IllegalArgumentException("Unknown kind");
                    };
                    boolean dynamic = kind == PortForward.Kind.DYNAMIC;
                    forwards.add(new PortForward(kind, text(forward.get("host")),
                            Integer.parseInt(text(forward.get("port"))),
                            dynamic ? "" : text(forward.get("targetAddress")),
                            dynamic ? 0 : Integer.parseInt(text(forward.get("targetPort")))));
                } catch (IllegalArgumentException _) {
                    notes.add(tr("tabbyConfig.badForward"));
                }
            }
            return List.copyOf(forwards);
        }

        /** Names of the group and of those that contain it. Old profiles have the name itself. */
        private String group(String id) {
            if (id.isEmpty()) {
                return DEFAULT_GROUP;
            }
            var names = new ArrayList<String>();
            var seen = new HashSet<String>();
            for (var current = id; !current.isEmpty() && seen.add(current); ) {
                var group = groups.get(current);
                if (group == null) {
                    names.addFirst(current);
                    break;
                }
                names.addFirst(text(group.get("name")));
                current = text(group.get("parentGroupId"));
            }
            names.removeIf(String::isEmpty);
            return names.isEmpty() ? DEFAULT_GROUP : String.join(" / ", names);
        }
    }
}
