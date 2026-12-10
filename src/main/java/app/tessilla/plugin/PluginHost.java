package app.tessilla.plugin;

import app.tessilla.plugin.PluginLoader.Candidate;
import app.tessilla.plugin.PluginStatus.State;
import app.tessilla.plugin.api.PluginInfo;
import app.tessilla.plugin.api.PluginStore;
import app.tessilla.plugin.api.TessillaPlugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static app.tessilla.i18n.Texts.tr;

/**
 * Starts the plugins and stops them. A plugin that fails is left out and reported, and the others go
 * on. The built-in plugins start first, then the external ones; each group in the order of the ids.
 * Plugins are never loaded or unloaded while Tessilla runs: changes take effect at the next start.
 */
public final class PluginHost {

    private static final Logger LOG = LoggerFactory.getLogger(PluginHost.class);
    private static final Comparator<PluginStatus> ORDER =
            Comparator.comparing((PluginStatus status) -> !status.builtIn()).thenComparing(PluginStatus::id);

    private record Running(PluginInfo info, TessillaPlugin plugin, HostContext context, ClassLoader loader) {
    }

    private final PluginLoader loader;
    private final Set<String> disabled;
    private final boolean safeMode;
    private final ClassVersions versions;
    private final Extensions extensions;
    private final AppServices services;
    private final Function<String, PluginStore> stores;
    private final List<PluginStatus> statuses = new ArrayList<>();
    private final List<Running> running = new ArrayList<>();
    private boolean started;

    /**
     * @param disabled the ids of the plugins that the user turned off
     * @param safeMode whether to leave out every external plugin
     */
    public PluginHost(PluginLoader loader, Set<String> disabled, boolean safeMode, AppServices services) {
        this(loader, disabled, safeMode, ClassVersions.current(), services, Folders::of);
    }

    PluginHost(PluginLoader loader, Set<String> disabled, boolean safeMode, ClassVersions versions,
               AppServices services, Function<String, PluginStore> stores) {
        this.loader = loader;
        this.disabled = Set.copyOf(disabled);
        this.safeMode = safeMode;
        this.versions = versions;
        this.extensions = new Extensions();
        this.services = services;
        this.stores = stores;
    }

    /** What the plugins added, once they started. */
    public Extensions extensions() {
        return extensions;
    }

    /** Finds the plugins and starts those that can be. Called once. */
    public void start() {
        if (started) {
            throw new IllegalStateException("The plugins have already been started");
        }
        started = true;
        var found = new ArrayList<Candidate>(loader.builtIn());
        found.addAll(loader.external());
        // The first plugin with an id wins: the built-in ones, then the places in their order.
        var chosen = new LinkedHashMap<String, Candidate>();
        // After the plugins that start, so that with the same id the one that won comes first.
        var rejected = new ArrayList<PluginStatus>();
        for (var candidate : found) {
            if (candidate.descriptor() == null) {
                var name = candidate.source().getFileName().toString();
                rejected.add(new PluginStatus(name, name, "", candidate.builtIn(), candidate.source(),
                        State.INVALID, candidate.problem()));
                continue;
            }
            var id = candidate.descriptor().info().id();
            var first = chosen.putIfAbsent(id, candidate);
            if (first != null) {
                rejected.add(status(candidate, State.DUPLICATE, tr("plugins.duplicate", first.source())));
            }
        }
        chosen.values().stream()
                .sorted(Comparator.comparing((Candidate candidate) -> !candidate.builtIn())
                        .thenComparing(candidate -> candidate.descriptor().info().id()))
                .forEach(candidate -> statuses.add(start(candidate)));
        statuses.addAll(rejected);
        // Stable: among equal ids, the order above stays.
        statuses.sort(ORDER);
        for (var status : statuses) {
            if (status.problem().isEmpty()) {
                LOG.info("Plugin {} {}: {}", status.id(), status.version(), status.state());
            } else {
                LOG.warn("Plugin {} {}: {}, {}", status.id(), status.version(), status.state(), status.problem());
            }
        }
    }

    private PluginStatus start(Candidate candidate) {
        var descriptor = candidate.descriptor();
        var info = descriptor.info();
        if (disabled.contains(info.id())) {
            return status(candidate, State.DISABLED, "");
        }
        if (safeMode && !candidate.builtIn()) {
            return status(candidate, State.SAFE_MODE, "");
        }
        var apiProblem = descriptor.apiProblem();
        if (!apiProblem.isEmpty()) {
            return status(candidate, State.INCOMPATIBLE, apiProblem);
        }
        if (!candidate.builtIn()) {
            try {
                var problem = versions.check(candidate.source());
                if (problem.isPresent()) {
                    return status(candidate, State.INCOMPATIBLE, problem.get());
                }
            } catch (IOException e) {
                return status(candidate, State.INVALID,
                        tr("plugins.unreadable", candidate.source(), e.getMessage()));
            }
        }
        ClassLoader classes = null;
        HostContext context = null;
        try {
            classes = loader.open(candidate);
            var type = Class.forName(descriptor.className(), true, classes);
            if (!TessillaPlugin.class.isAssignableFrom(type)) {
                close(classes);
                return status(candidate, State.FAILED, tr("plugins.notAPlugin", descriptor.className()));
            }
            var plugin = type.asSubclass(TessillaPlugin.class).getConstructor().newInstance();
            context = new HostContext(info, classes, extensions, services, stores.apply(info.id()));
            plugin.start(context);
            context.started();
            running.add(new Running(info, plugin, context, classes));
            return status(candidate, State.ACTIVE, "");
        } catch (Exception | LinkageError e) {
            var cause = e instanceof InvocationTargetException invocation && invocation.getCause() != null
                    ? invocation.getCause() : e;
            LOG.warn("Could not start the plugin {}", info.id(), cause);
            if (context != null) {
                context.undo();
            }
            close(classes);
            return status(candidate, State.FAILED, tr("plugins.failed", describe(cause)));
        }
    }

    /** Stops the plugins in the reverse order, and takes away what they registered. */
    public void stop() {
        for (var plugin : running.reversed()) {
            try {
                plugin.plugin().stop();
            } catch (Exception | LinkageError e) {
                LOG.warn("Could not stop the plugin {}", plugin.info().id(), e);
            }
            plugin.context().undo();
            close(plugin.loader());
        }
        running.clear();
    }

    /** Every plugin found, the built-in ones first, then in the order of the ids. */
    public List<PluginStatus> plugins() {
        return List.copyOf(statuses);
    }

    private static PluginStatus status(Candidate candidate, State state, String problem) {
        var info = candidate.descriptor().info();
        return new PluginStatus(info.id(), info.name(), info.version(), info.builtIn(), candidate.source(), state,
                problem);
    }

    private static String describe(Throwable problem) {
        var message = problem.getMessage();
        var type = problem.getClass().getSimpleName();
        return message == null || message.isBlank() ? type : type + ": " + message;
    }

    /** Only the class loaders of external plugins are closed: the built-in ones share that of Tessilla. */
    private static void close(ClassLoader classes) {
        if (classes instanceof URLClassLoader own) {
            try {
                own.close();
            } catch (IOException e) {
                LOG.warn("Could not close the classes of a plugin", e);
            }
        }
    }
}
