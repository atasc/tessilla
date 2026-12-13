package app.tessilla.files;

import app.tessilla.storage.PrivateFile;
import app.tessilla.storage.UserDirectories;
import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static app.tessilla.i18n.Texts.tr;

/**
 * Favorite folders, and the last local and remote folders used with each host. The file is read for each
 * operation, so several windows can use it. A file that cannot be understood is never overwritten.
 */
public final class Places {

  private static final int VERSION = 1;

  /**
   * Favorite folders, in the order chosen by the user.
   *
   * @param own    those of one host, or of this computer
   * @param shared those of every host; always empty for this computer
   */
  public record Favorites(List<String> own, List<String> shared) {

    public Favorites {
      own = List.copyOf(own);
      shared = List.copyOf(shared);
    }
  }

  /**
   * @param lastLocal last local folder, or null
   * @param site       last web site, or null. Without it nothing is saved, so that older versions,
   *                   which do not know it, can still read the file
   * @param lastRemote last remote folder, or null; saved only if there is one, as the site
   */
  private record Host(List<String> favorites, String lastLocal,
                      @JsonInclude(JsonInclude.Include.NON_NULL) WebSite site,
                      @JsonInclude(JsonInclude.Include.NON_NULL) String lastRemote) {

    private Host {
      favorites = favorites == null ? List.of() : List.copyOf(favorites);
    }

    private Host withFavorites(List<String> chosen) {
      return new Host(chosen, lastLocal, site, lastRemote);
    }
  }

  /**
   * @param shared favorites of every host. If there are none, they are not saved, so that older
   *               versions, which do not know them, can still read the file
   */
  private record Contents(int version, List<String> local, Map<String, Host> hosts,
                          @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> shared) {

    private Contents {
      local = local == null ? List.of() : List.copyOf(local);
      hosts = hosts == null ? Map.of() : Map.copyOf(hosts);
      shared = shared == null ? List.of() : List.copyOf(shared);
    }

    private Host host(String key) {
      return hosts.getOrDefault(key, new Host(List.of(), null, null, null));
    }

    private Contents with(String key, Host host) {
      var changed = new TreeMap<>(hosts);
      changed.put(key, host);
      return new Contents(version, local, changed, shared);
    }

    private Favorites favorites(String key) {
      return new Favorites(host(key).favorites(), shared);
    }
  }

  private interface Change {
    Contents apply(Contents now) throws IOException;
  }

  private final JsonMapper json = JsonMapper.builder()
      .enable(SerializationFeature.INDENT_OUTPUT)
      .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .build();
  /**
   * Null to remember only until the process ends.
   */
  private final Path file;
  private Contents memory = new Contents(VERSION, List.of(), Map.of(), List.of());

  public Places(Path file) {
    this.file = file;
  }

  /**
   * Remembers nothing after the process ends.
   */
  public static Places inMemory() {
    return new Places(null);
  }

  public static Path defaultFile() {
    return UserDirectories.config().resolve("places.json");
  }

  public List<String> local() throws IOException {
    return load().local();
  }

  public void setLocal(String folder, boolean favorite) throws IOException {
    change(now -> new Contents(VERSION, with(now.local(), folder, favorite), now.hosts(),
        now.shared()));
  }

  /**
   * Replaces all the favorites of this computer, unless they are not the given ones any more.
   */
  public void replaceLocal(List<String> before, List<String> after) throws IOException {
    change(now -> {
      check(now.local(), before);
      return new Contents(VERSION, after, now.hosts(), now.shared());
    });
  }

  /**
   * @param host key of the kind of session, which stays the same if its address changes
   */
  public List<String> remote(String host) throws IOException {
    return load().host(host).favorites();
  }

  /**
   * The favorites of a host, and those of every host.
   */
  public Favorites favorites(String host) throws IOException {
    return load().favorites(host);
  }

  /**
   * Replaces the favorites of a host and those of every host, unless they are not the given ones any more.
   */
  public void replace(String host, Favorites before, Favorites after) throws IOException {
    change(now -> {
      check(now.favorites(host), before);
      var changed = now.with(host, now.host(host).withFavorites(after.own()));
      return new Contents(VERSION, changed.local(), changed.hosts(), after.shared());
    });
  }

  /**
   * Another window, or another copy of Tessilla, may have changed them in the meantime.
   */
  private static void check(Object now, Object expected) throws FilesException {
    if (!now.equals(expected)) {
      throw new FilesException(tr("places.changed"));
    }
  }

  public void setRemote(String host, String folder, boolean favorite) throws IOException {
    change(now -> now.with(host, now.host(host).withFavorites(with(now.host(host).favorites(), folder, favorite))));
  }

  public Optional<String> lastLocal(String host) throws IOException {
    return Optional.ofNullable(load().host(host).lastLocal());
  }

  public void setLastLocal(String host, String folder) throws IOException {
    change(now -> {
      var was = now.host(host);
      return now.with(host, new Host(was.favorites(), folder, was.site(), was.lastRemote()));
    });
  }

  /**
   * The remote folder used last time with a host.
   */
  public Optional<String> lastRemote(String host) throws IOException {
    return Optional.ofNullable(load().host(host).lastRemote());
  }

  public void setLastRemote(String host, String folder) throws IOException {
    change(now -> {
      var was = now.host(host);
      return now.with(host, new Host(was.favorites(), was.lastLocal(), was.site(), folder));
    });
  }

  /**
   * The web site used last time with a host.
   */
  public Optional<WebSite> site(String host) throws IOException {
    return Optional.ofNullable(load().host(host).site());
  }

  public void setSite(String host, WebSite site) throws IOException {
    change(now -> {
      var was = now.host(host);
      return now.with(host, new Host(was.favorites(), was.lastLocal(), site, was.lastRemote()));
    });
  }

  private static List<String> with(List<String> folders, String folder, boolean favorite) {
    var changed = new ArrayList<>(folders);
    if (!favorite) {
      changed.remove(folder);
    } else if (!changed.contains(folder)) {
      // At the end, because the order of the others was chosen by the user.
      changed.add(folder);
    }
    return changed;
  }

  private synchronized Contents load() throws IOException {
    if (file == null || !Files.exists(file)) {
      return memory;
    }
    try {
      var contents = json.readValue(Files.readAllBytes(file), Contents.class);
      if (contents == null || contents.version() != VERSION) {
        throw new IOException(tr("places.version", file));
      }
      return contents;
    } catch (JacksonException | NullPointerException e) {
      throw new IOException(tr("places.invalid", file), e);
    }
  }

  private synchronized void change(Change change) throws IOException {
    var before = load();
    var after = change.apply(before);
    if (after.equals(before)) {
      return;
    }
    if (file == null) {
      memory = after;
    } else {
      PrivateFile.replace(file, json.writeValueAsBytes(after));
    }
  }
}
