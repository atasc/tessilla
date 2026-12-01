package app.tessera.importing;

import app.tessera.ssh.AuthMethod;
import app.tessera.ssh.PortForward;
import app.tessera.ssh.PortForward.Kind;
import app.tessera.ssh.SshHost;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Reads the hosts of an OpenSSH client configuration. Like OpenSSH, it uses the first value found
 * for most options. It never runs commands from the file, so conditions that need them are left out.
 */
public final class SshConfigReader {

    public static final String GROUP = "~/.ssh/config";

    private static final int MAX_DEPTH = 16;
    private static final int MAX_FILES = 200;
    /** Enough to notice that there is more than one jump host, also when they form a loop. */
    private static final int MAX_JUMPS = 2;
    private static final long MAX_FILE_BYTES = 1024 * 1024;
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{[^}]*}");
    /** "[address:]port", where an IPv6 address needs square brackets. */
    private static final Pattern LISTEN =
            Pattern.compile("(?:(?:\\[(?<v6>[^]]*)]|(?<host>[^:/\\[\\]]*)):)?(?<port>\\d+)");

    private static final Pattern JUMP = Pattern.compile(
            "(?:(?<user>[^@\\s]+)@)?(?:\\[(?<v6>[^]]+)]|(?<host>[^:\\s\\[\\]@]+))(?::(?<port>\\d+))?");

    /** Options that can be given several times, and whose values all count. */
    private static final Set<String> REPEATED =
            Set.of("identityfile", "localforward", "remoteforward", "dynamicforward");

    /** An option, and the conditions that must all be true for a host to use it. */
    private record Option(String name, List<String> values, List<Predicate<String>> conditions) {

        private boolean appliesTo(String alias) {
            return conditions.stream().allMatch(condition -> condition.test(alias));
        }
    }

    /** A host name written without wildcards, and the conditions of the file that contains it. */
    private record Alias(String name, List<Predicate<String>> conditions) {
    }

    private final Path home;
    private final String localUser;
    private final List<Option> options = new ArrayList<>();
    private final List<Alias> aliases = new ArrayList<>();
    private final Set<String> warnings = new LinkedHashSet<>();
    private int filesRead;
    /** How many jump hosts are being resolved, one for the other. */
    private int jumpDepth;

    private SshConfigReader(Path home, String localUser) {
        this.home = home;
        this.localUser = localUser;
    }

    /**
     * Reads a configuration.
     *
     * @param home      folder used for {@code ~}, and for relative files to include
     * @param localUser user of the hosts that do not have one
     */
    public static ImportResult read(Path file, Path home, String localUser) throws IOException {
        var reader = new SshConfigReader(home, localUser);
        reader.parse(file, List.of(), 0);
        return reader.resolveAll();
    }

    // --- Reading files ---

    private void parse(Path file, List<Predicate<String>> outer, int depth) throws IOException {
        if (depth > MAX_DEPTH || ++filesRead > MAX_FILES) {
            throw new IOException("Troppi file inclusi nella configurazione SSH");
        }
        if (Files.size(file) > MAX_FILE_BYTES) {
            throw new IOException("File troppo grande: " + file);
        }
        var conditions = outer;
        // Bytes that are not valid UTF-8 are replaced, so a strange comment cannot hide the other lines.
        var text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        for (var line : text.split("\\R")) {
            var words = split(line);
            if (words.isEmpty()) {
                continue;
            }
            var name = words.getFirst().toLowerCase(Locale.ROOT);
            var values = words.subList(1, words.size());
            if (values.isEmpty()) {
                warnings.add("Una riga con \"" + name + "\" non ha un valore ed è stata ignorata");
                continue;
            }
            switch (name) {
                case "host" -> {
                    var enclosing = outer;
                    conditions = with(outer, alias -> matches(values, alias));
                    values.stream().filter(value -> !value.startsWith("!") && !isPattern(value))
                            .forEach(value -> aliases.add(new Alias(value, enclosing)));
                }
                case "match" -> {
                    boolean all = values.size() == 1 && values.getFirst().equalsIgnoreCase("all");
                    conditions = with(outer, _ -> all);
                    if (!all) {
                        warnings.add("Le sezioni Match non sono supportate e sono state ignorate: "
                                + "alcuni host potrebbero avere opzioni diverse");
                    }
                }
                case "include" -> {
                    for (var value : values) {
                        for (var included : find(value)) {
                            parse(included, conditions, depth + 1);
                        }
                    }
                }
                default -> options.add(new Option(name, List.copyOf(values), conditions));
            }
        }
    }

    private static List<Predicate<String>> with(List<Predicate<String>> conditions, Predicate<String> added) {
        var result = new ArrayList<>(conditions);
        result.add(added);
        return List.copyOf(result);
    }

    /** Finds the files of an Include, sorted by name. Missing ones are normal. */
    private List<Path> find(String value) {
        if (VARIABLE.matcher(value).find()) {
            warnings.add("Un Include con una variabile d'ambiente è stato ignorato");
            return List.of();
        }
        var pattern = value.startsWith("~/") ? home.resolve(value.substring(2)) : home.resolve(".ssh").resolve(value);
        var found = new ArrayList<Path>();
        expand(pattern.getRoot(), pattern, 0, found);
        return found;
    }

    /** Expands the wildcards of one folder at a time. */
    private void expand(Path current, Path pattern, int index, List<Path> found) {
        if (index == pattern.getNameCount()) {
            if (Files.isRegularFile(current) && Files.isReadable(current)) {
                found.add(current);
            }
            return;
        }
        var name = pattern.getName(index).toString();
        if (!isPattern(name)) {
            expand(current.resolve(name), pattern, index + 1, found);
            return;
        }
        var matching = new TreeSet<Path>();
        try (DirectoryStream<Path> children = Files.newDirectoryStream(current)) {
            for (var child : children) {
                var childName = child.getFileName().toString();
                // As in shells, a wildcard does not match hidden files.
                if ((name.startsWith(".") || !childName.startsWith(".")) && matchesPattern(name, childName)) {
                    matching.add(child);
                }
            }
        } catch (IOException _) {
            return;
        }
        matching.forEach(child -> expand(child, pattern, index + 1, found));
    }

    /** Splits a line into words. Quotes group words, and {@code =} can follow the first one. */
    static List<String> split(String line) {
        var words = new ArrayList<String>();
        int i = 0;
        while (true) {
            while (i < line.length() && (Character.isWhitespace(line.charAt(i))
                    || words.size() == 1 && line.charAt(i) == '=')) {
                if (line.charAt(i) == '=') {
                    // Only one separator is allowed: another one belongs to the value.
                    i++;
                    while (i < line.length() && Character.isWhitespace(line.charAt(i))) {
                        i++;
                    }
                    break;
                }
                i++;
            }
            if (i >= line.length() || line.charAt(i) == '#') {
                return words;
            }
            var word = new StringBuilder();
            boolean quoted = false;
            for (; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == '"') {
                    quoted = !quoted;
                } else if (!quoted && (Character.isWhitespace(c) || words.isEmpty() && c == '=')) {
                    break;
                } else {
                    word.append(c);
                }
            }
            words.add(word.toString());
        }
    }

    // --- Patterns ---

    private static boolean isPattern(String text) {
        return text.indexOf('*') >= 0 || text.indexOf('?') >= 0;
    }

    /** At least one pattern must match, and none of those that start with {@code !}. */
    private static boolean matches(List<String> patterns, String alias) {
        boolean found = false;
        for (var pattern : patterns) {
            if (pattern.startsWith("!")) {
                if (matchesPattern(pattern.substring(1), alias)) {
                    return false;
                }
            } else {
                found |= matchesPattern(pattern, alias);
            }
        }
        return found;
    }

    /** Compares without regular expressions, whose time can explode with many wildcards. */
    static boolean matchesPattern(String pattern, String text) {
        int p = 0;
        int t = 0;
        int star = -1;
        int retry = 0;
        while (t < text.length()) {
            if (p < pattern.length() && pattern.charAt(p) == '*') {
                star = p++;
                retry = t;
            } else if (p < pattern.length() && (pattern.charAt(p) == '?' || pattern.charAt(p) == text.charAt(t))) {
                p++;
                t++;
            } else if (star >= 0) {
                p = star + 1;
                t = ++retry;
            } else {
                return false;
            }
        }
        while (p < pattern.length() && pattern.charAt(p) == '*') {
            p++;
        }
        return p == pattern.length();
    }

    // --- Building hosts ---

    /** A part of the configuration cannot be represented, so the host must be left out. */
    private static final class Unsupported extends Exception {

        private Unsupported(String reason) {
            super(reason);
        }
    }

    private ImportResult resolveAll() {
        var hosts = new LinkedHashMap<String, ImportedHost>();
        var names = new LinkedHashSet<String>();
        aliases.stream().filter(alias -> alias.conditions().stream().allMatch(test -> test.test(alias.name())))
                .forEach(alias -> names.add(alias.name()));
        for (var name : names) {
            try {
                hosts.put(name, resolve(name, hosts));
            } catch (Unsupported | IllegalArgumentException e) {
                warnings.add(name + " non è stato importato: " + e.getMessage());
            }
        }
        removeUnusable(hosts);
        return new ImportResult(List.copyOf(hosts.values()), List.copyOf(warnings));
    }

    /** Tessera supports one jump host, and a host must never be reached without its own. */
    private void removeUnusable(Map<String, ImportedHost> hosts) {
        var problems = new HashMap<String, String>();
        for (var host : hosts.values()) {
            if (host.jumpKey().isEmpty()) {
                continue;
            }
            var jump = hosts.get(host.jumpKey());
            if (jump == null) {
                problems.put(host.key(), "il suo jump host non si può importare");
            } else if (!jump.jumpKey().isEmpty()) {
                problems.put(host.key(), "servirebbero più jump host uno dopo l'altro");
            }
        }
        problems.forEach((key, problem) -> {
            hosts.remove(key);
            warnings.add(key + " non è stato importato: " + problem);
        });
        if (!problems.isEmpty()) {
            // Other hosts may go through the ones just removed.
            removeUnusable(hosts);
        }
    }

    private ImportedHost resolve(String alias, Map<String, ImportedHost> hosts) throws Unsupported {
        var first = new HashMap<String, List<String>>();
        var repeated = new HashMap<String, List<List<String>>>();
        for (var option : options) {
            if (!option.appliesTo(alias)) {
                continue;
            }
            if (REPEATED.contains(option.name())) {
                repeated.computeIfAbsent(option.name(), _ -> new ArrayList<>()).add(option.values());
            } else {
                first.putIfAbsent(option.name(), option.values());
            }
        }
        if (value(first, "proxycommand").filter(text -> !text.equalsIgnoreCase("none")).isPresent()) {
            throw new Unsupported("usa ProxyCommand, che Tessera non supporta");
        }
        var notes = new ArrayList<String>();
        int port = port(value(first, "port").orElse(Integer.toString(SshHost.DEFAULT_PORT)));
        var user = value(first, "user").orElse(localUser);
        var address = expand(value(first, "hostname").orElse("%h"), Map.of('h', alias, 'n', alias))
                .orElseThrow(() -> new Unsupported("l'indirizzo usa variabili non supportate"));
        var keyFile = keyFile(repeated.getOrDefault("identityfile", List.of()), alias, address, port, user, notes);
        boolean onlyKey = !keyFile.isEmpty()
                && value(first, "identitiesonly").filter("yes"::equalsIgnoreCase).isPresent();
        var forwards = forwards(repeated, notes);
        var jumpKey = jump(value(first, "proxyjump").orElse("none"), alias, hosts);
        // Checks the address, the port and the user.
        new SshHost(address, port, user, AuthMethod.AUTO, Optional.empty());
        return new ImportedHost(alias, alias, GROUP, address, port, user,
                onlyKey ? AuthMethod.KEY : AuthMethod.AUTO, keyFile, jumpKey, forwards, true,
                Optional.empty(), Optional.empty(), notes);
    }

    private static Optional<String> value(Map<String, List<String>> values, String name) {
        return Optional.ofNullable(values.get(name)).map(List::getFirst);
    }

    private static int port(String text) throws Unsupported {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException _) {
            throw new Unsupported("la porta non è valida");
        }
    }

    private String keyFile(List<List<String>> files, String alias, String address, int port, String user,
                           List<String> notes) {
        var usable = new ArrayList<String>();
        for (var values : files) {
            var file = values.getFirst();
            if (file.equalsIgnoreCase("none")) {
                continue;
            }
            var expanded = expand(file, Map.of('d', home.toString(), 'h', address, 'n', alias,
                    'p', Integer.toString(port), 'r', user, 'u', localUser));
            if (expanded.isEmpty()) {
                notes.add("Una chiave privata usa variabili non supportate");
                continue;
            }
            var path = expanded.get();
            usable.add(path.startsWith("~/") || path.startsWith("/") ? path
                    : home.resolve(path).toString());
        }
        if (usable.size() > 1) {
            notes.add("Delle " + usable.size() + " chiavi private si usa solo la prima");
        }
        return usable.isEmpty() ? "" : usable.getFirst();
    }

    /** Replaces the tokens that start with {@code %}. Empty if one of them is not supported. */
    static Optional<String> expand(String text, Map<Character, String> tokens) {
        if (VARIABLE.matcher(text).find()) {
            return Optional.empty();
        }
        var result = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != '%') {
                result.append(c);
                continue;
            }
            if (++i == text.length()) {
                return Optional.empty();
            }
            char token = text.charAt(i);
            var replacement = token == '%' ? "%" : tokens.get(token);
            if (replacement == null) {
                return Optional.empty();
            }
            result.append(replacement);
        }
        return Optional.of(result.toString());
    }

    /** Returns the key of the jump host, and adds it if it is written as an address. */
    private String jump(String text, String alias, Map<String, ImportedHost> hosts) throws Unsupported {
        if (text.equalsIgnoreCase("none")) {
            return "";
        }
        if (text.contains(",")) {
            throw new Unsupported("servirebbero più jump host uno dopo l'altro");
        }
        if (text.startsWith("ssh://")) {
            throw new Unsupported("il jump host è scritto in un formato non supportato");
        }
        if (text.equals(alias)) {
            throw new Unsupported("sarebbe il jump host di se stesso");
        }
        if (aliases.stream().anyMatch(known -> known.name().equals(text))) {
            return text;
        }
        // As in OpenSSH, the name may be an alias, and what is written here wins over its options.
        var match = JUMP.matcher(text);
        if (!match.matches()) {
            throw new Unsupported("il jump host è scritto in un formato non supportato");
        }
        var name = match.group("v6") != null ? match.group("v6") : match.group("host");
        if (name.equals(alias)) {
            throw new Unsupported("sarebbe il jump host di se stesso");
        }
        var key = "jump:" + text;
        if (!hosts.containsKey(key)) {
            if (jumpDepth >= MAX_JUMPS) {
                throw new Unsupported("servirebbero più jump host uno dopo l'altro");
            }
            ImportedHost base;
            jumpDepth++;
            try {
                base = resolve(name, hosts);
            } finally {
                jumpDepth--;
            }
            hosts.put(key, new ImportedHost(key, text, GROUP, base.host(),
                    match.group("port") == null ? base.port() : port(match.group("port")),
                    match.group("user") == null ? base.user() : match.group("user"),
                    base.auth(), base.keyFile(), base.jumpKey(), List.of(), true, Optional.empty(),
                    Optional.empty(), base.notes()));
        }
        return key;
    }

    // --- Forwarded ports ---

    private static List<PortForward> forwards(Map<String, List<List<String>>> options, List<String> notes) {
        var forwards = new LinkedHashSet<PortForward>();
        options.getOrDefault("localforward", List.of()).forEach(values -> add(forwards, notes, Kind.LOCAL, values));
        options.getOrDefault("remoteforward", List.of()).forEach(values -> add(forwards, notes, Kind.REMOTE, values));
        options.getOrDefault("dynamicforward", List.of()).forEach(values -> add(forwards, notes, Kind.DYNAMIC, values));
        return List.copyOf(forwards);
    }

    private static void add(Set<PortForward> forwards, List<String> notes, Kind kind, List<String> values) {
        try {
            var bind = LISTEN.matcher(values.getFirst());
            if (!bind.matches()) {
                throw new IllegalArgumentException("Unsupported address");
            }
            var bindHost = bind.group("v6") != null ? bind.group("v6") : bind.group("host");
            // An empty address or an asterisk means every interface.
            var listen = bindHost == null ? "" : bindHost.isEmpty() || bindHost.equals("*") ? "0.0.0.0" : bindHost;
            int bindPort = Integer.parseInt(bind.group("port"));
            if (kind == Kind.DYNAMIC) {
                forwards.add(new PortForward(kind, listen, bindPort, "", 0));
                return;
            }
            var target = LISTEN.matcher(values.size() > 1 ? values.get(1) : "");
            if (!target.matches()) {
                throw new IllegalArgumentException("Unsupported target");
            }
            forwards.add(new PortForward(kind, listen, bindPort,
                    target.group("v6") != null ? target.group("v6") : target.group("host"),
                    Integer.parseInt(target.group("port"))));
        } catch (IllegalArgumentException _) {
            notes.add("Una porta inoltrata ha un formato non supportato");
        }
    }
}
