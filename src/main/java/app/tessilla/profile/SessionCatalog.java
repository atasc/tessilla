package app.tessilla.profile;

import app.tessilla.ssh.*;
import app.tessilla.terminal.ConfirmedFactory;
import app.tessilla.terminal.SudoPassword;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.terminal.UserPrompts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static app.tessilla.i18n.Texts.tr;

/**
 * Creates every kind of session. Each kind has a key, without secrets, from which it can be created
 * again after a restart.
 */
public final class SessionCatalog {

  private static final Logger LOG = LoggerFactory.getLogger(SessionCatalog.class);
  private static final String LOCAL = "local";
  private static final String SAVED = "host:";
  private static final String QUICK = "ssh:";

  /**
   * Reads the saved hosts.
   */
  @FunctionalInterface
  public interface HostSource {
    List<HostProfile> load() throws IOException;
  }

  /**
   * Opens a local shell.
   */
  @FunctionalInterface
  public interface Shell {
    TerminalSession open(int columns, int rows) throws Exception;
  }

  private final Shell shell;
  private final HostSource hosts;
  private final RouteResolver routes;
  private final SshEnvironment environment;

  public SessionCatalog(Shell shell, HostSource hosts, RouteResolver routes, SshEnvironment environment) {
    this.shell = shell;
    this.hosts = hosts;
    this.routes = routes;
    this.environment = environment;
  }

  public TerminalSession.Factory local() {
    return new TerminalSession.Factory() {
      @Override
      public TerminalSession open(int columns, int rows, UserPrompts prompts) throws Exception {
        return shell.open(columns, rows);
      }

      @Override
      public String key() {
        return LOCAL;
      }
    };
  }

  /**
   * The key of the sessions of a saved host.
   */
  public static String keyOf(HostProfile profile) {
    return SAVED + profile.id();
  }

  public TerminalSession.Factory saved(HostProfile profile) {
    return saved(profile.id(), profile.name());
  }

  /**
   * The key of the sessions opened by address, without a saved host, to this user, host and port.
   */
  public static String quickKeyOf(String user, String host, int port) {
    return QUICK + user + "@[" + host + "]:" + port;
  }

  public TerminalSession.Factory quick(SshHost host) {
    var key = quickKeyOf(host.user(), host.host(), host.port());
    return SshTerminal.factory(_ -> ConnectionSpec.shared(SshRoute.direct(host)), environment, host.label(), key);
  }

  /**
   * Creates the session of a key again. Remote sessions ask before they connect.
   *
   * @throws IllegalArgumentException if the key is not valid
   */
  public TerminalSession.Factory restore(String key) {
    return restorer(hosts).apply(key);
  }

  /**
   * Restores one layout. Read the titles once, only if a saved host is present. Each pane
   * still gets its own confirmation and {@link #setup} reads the current host at connection time.
   */
  public Function<String, TerminalSession.Factory> restorer(HostSource source) {
    var names = LazyConstant.of(() -> namesOf(source));
    return key -> restore(key, names);
  }

  private TerminalSession.Factory restore(String key, LazyConstant<Map<UUID, String>> names) {
    if (key.equals(LOCAL)) {
      return local();
    }
    if (key.startsWith(SAVED)) {
      var id = UUID.fromString(key.substring(SAVED.length()));
      return confirmed(saved(id, names.get().getOrDefault(id, tr("sessionCatalog.sshHost"))));
    }
    if (key.startsWith(QUICK)) {
      return confirmed(quick(SshHost.parse(key.substring(QUICK.length()), "")));
    }
    throw new IllegalArgumentException("Unknown kind of session");
  }

  /**
   * Reads the host again for each connection, so that its changes are used at once.
   */
  private TerminalSession.Factory saved(UUID id, String title) {
    return SshTerminal.configured(prompts -> setup(id, prompts), environment, title, SAVED + id);
  }

  /**
   * Describes the connection to a saved host, with its credentials. It may ask for the master
   * password, so call it on a background thread.
   */
  public SshSetup setup(UUID id, UserPrompts prompts) throws IOException {
    var current = hosts.load();
    var profile = find(current, id).orElseThrow(() -> new SshFailure(tr("sessionCatalog.notSaved")));
    var jump = profile.jump() == null ? Optional.<HostProfile>empty() : find(current, profile.jump());
    var route = routes.resolve(profile, jump, prompts);
    return new SshSetup(new ConnectionSpec(route, profile.forwards(), profile.reuse()), profile.files(),
        profile.startCommand(), profile.offersSudoPassword() ? sudoPassword(route.destination())
        : Optional.empty());
  }

  /**
   * The saved password of the login, if there is one.
   */
  private static Optional<SudoPassword> sudoPassword(SshHost login) {
    return login.auth() != AuthMethod.PASSWORD ? Optional.empty()
        : login.secret().filter(secret -> !secret.isEmpty())
        .map(secret -> new SudoPassword(login.user(), secret));
  }

  /**
   * The saved hosts.
   */
  public List<HostProfile> hosts() throws IOException {
    return hosts.load();
  }

  public SshEnvironment environment() {
    return environment;
  }

  private static Map<UUID, String> namesOf(HostSource source) {
    try {
      var names = new HashMap<UUID, String>();
      for (var host : source.load()) {
        names.put(host.id(), host.name());
      }
      return names;
    } catch (IOException e) {
      LOG.warn("Could not read the hosts", e);
      return Map.of();
    }
  }

  private static Optional<HostProfile> find(List<HostProfile> hosts, UUID id) {
    return hosts.stream().filter(host -> host.id().equals(id)).findFirst();
  }

  private static TerminalSession.Factory confirmed(TerminalSession.Factory factory) {
    return new ConfirmedFactory(factory, tr("sessionCatalog.reconnectTitle", factory.title()),
        tr("sessionCatalog.reconnectMessage"), tr("sessionCatalog.reconnect"));
  }
}
