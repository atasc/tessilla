package app.tessilla.sync;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static app.tessilla.i18n.Texts.tr;

/**
 * Where the preferences are synchronized. User and password are in the vault.
 *
 * @param enabled         whether to synchronize automatically
 * @param url             address of a WebDAV server
 * @param folder          folder on the server, created if needed
 * @param credential      credential in the vault, with a password
 * @param intervalSeconds time between two automatic synchronizations
 */
public record SyncSettings(boolean enabled, String url, String folder, UUID credential, int intervalSeconds) {

    /** The name given by Tessera, the earlier name of the application: kept, so that the devices still find it. */
    public static final String FILE_NAME = "tessera-settings.json";
    public static final int MIN_INTERVAL = 20;
    public static final int MAX_INTERVAL = 86_400;
    public static final int DEFAULT_INTERVAL = 60;
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    public SyncSettings {
        url = url.strip();
        folder = folder.strip();
        checkUrl(url);
        segments(folder);
        if (credential == null) {
            throw new IllegalArgumentException(tr("syncSettings.credentialMissing"));
        }
        if (intervalSeconds < MIN_INTERVAL || intervalSeconds > MAX_INTERVAL) {
            throw new IllegalArgumentException(tr("syncSettings.intervalRange", MIN_INTERVAL, MAX_INTERVAL));
        }
    }

    /** Identifies the file and the account. With another one, the last preferences are not known. */
    String place() {
        return credential + " " + file();
    }

    /** The file with the preferences. */
    URI file() {
        return resolve(Stream.concat(segments(folder).stream(), Stream.of(FILE_NAME)).toList(), false);
    }

    /** The folders to create, from the outer one. */
    List<URI> folders() {
        var folders = new ArrayList<URI>();
        var segments = segments(folder);
        for (int count = 1; count <= segments.size(); count++) {
            folders.add(resolve(segments.subList(0, count), true));
        }
        return folders;
    }

    private URI resolve(List<String> segments, boolean isFolder) {
        var base = URI.create(url);
        var start = Objects.requireNonNullElse(base.getPath(), "").replaceAll("/+$", "");
        var path = start + "/" + String.join("/", segments) + (isFolder ? "/" : "");
        try {
            // Escapes the path.
            var resolved = new URI(base.getScheme(), null, base.getHost(), base.getPort(), path, null, null);
            return URI.create(resolved.toASCIIString());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(tr("syncSettings.invalidUrl"), e);
        }
    }

    private static void checkUrl(String text) {
        URI uri;
        try {
            uri = new URI(text);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(tr("syncSettings.invalidUrl"), e);
        }
        if (uri.getHost() == null || uri.getScheme() == null) {
            throw new IllegalArgumentException(tr("syncSettings.incompleteUrl"));
        }
        if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException(tr("syncSettings.forbiddenUrl"));
        }
        boolean local = uri.getScheme().equalsIgnoreCase("http") && LOOPBACK.contains(uri.getHost());
        if (!uri.getScheme().equalsIgnoreCase("https") && !local) {
            throw new IllegalArgumentException(tr("syncSettings.needsHttps"));
        }
    }

    private static List<String> segments(String folder) {
        var segments = Stream.of(folder.split("/")).filter(part -> !part.isEmpty()).toList();
        if (segments.stream().anyMatch(part -> part.equals(".") || part.equals("..") || part.indexOf('\\') >= 0
                || part.chars().anyMatch(Character::isISOControl))) {
            throw new IllegalArgumentException(tr("syncSettings.invalidFolder"));
        }
        return segments;
    }
}
