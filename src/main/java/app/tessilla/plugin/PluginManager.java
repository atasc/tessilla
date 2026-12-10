package app.tessilla.plugin;

import app.tessilla.plugin.PluginLoader.Candidate;
import app.tessilla.plugin.PluginStatus.State;
import app.tessilla.plugin.api.PluginInfo;
import app.tessilla.storage.OwnerOnly;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static app.tessilla.i18n.Texts.tr;

/**
 * Turns plugins on and off, installs them from a JAR and removes them. Nothing changes while Tessilla
 * runs: every change takes effect at the next start, as when Tessilla loads the plugins.
 */
public final class PluginManager {

    /**
     * A JAR that the user chose to install.
     *
     * @param info    null if the descriptor cannot be read
     * @param problem why it cannot be installed, or empty
     */
    public record Inspection(Path jar, PluginInfo info, String problem) {

        public boolean installable() {
            return problem.isEmpty();
        }
    }

    private final Path settingsFile;
    private final Path folder;
    private final ClassVersions versions;
    private final Set<String> builtIn;
    private PluginSettings settings;

    /**
     * @param folder   where the installed plugins are, see {@link PluginLoader#defaultFolder()}
     * @param statuses the plugins found when Tessilla started
     */
    public PluginManager(Path settingsFile, Path folder, List<PluginStatus> statuses) throws IOException {
        this(settingsFile, folder, statuses, ClassVersions.current());
    }

    PluginManager(Path settingsFile, Path folder, List<PluginStatus> statuses, ClassVersions versions)
            throws IOException {
        this.settingsFile = settingsFile;
        this.folder = folder;
        this.versions = versions;
        this.builtIn = statuses.stream().filter(PluginStatus::builtIn).map(PluginStatus::id)
                .collect(Collectors.toUnmodifiableSet());
        this.settings = PluginSettings.load(settingsFile);
    }

    /** Whether the plugin will start the next time, unless something else prevents it. */
    public boolean enabled(String id) {
        return !settings.disabled().contains(id);
    }

    public void setEnabled(String id, boolean on) throws IOException {
        var changed = settings.withDisabled(id, !on);
        changed.save(settingsFile);
        settings = changed;
    }

    /** Whether the user can turn the plugin on and off: not when its descriptor is wrong or it is a copy. */
    public static boolean switchable(PluginStatus status) {
        return status.state() != State.INVALID && status.state() != State.DUPLICATE;
    }

    /** Only the JARs that were installed here: the others belong to Tessilla or to whoever put them there. */
    public boolean removable(PluginStatus status) {
        return !status.builtIn() && folder.equals(status.source().getParent()) && Files.isRegularFile(status.source());
    }

    /**
     * Removes the JAR of a plugin. If it runs, it goes on until Tessilla quits: its classes stay open.
     *
     * @throws IOException also when the system does not let an open file be deleted
     */
    public void remove(PluginStatus status) throws IOException {
        if (!removable(status)) {
            throw new IllegalArgumentException("Not an installed plugin: " + status.source());
        }
        Files.delete(status.source());
    }

    /** Reads a JAR, and says whether this Tessilla can run it. Nothing of it is loaded. */
    public Inspection inspect(Path jar) {
        Candidate candidate = new PluginLoader(PluginManager.class.getClassLoader(), List.of()).readJar(jar);
        if (candidate.descriptor() == null) {
            return new Inspection(jar, null, candidate.problem());
        }
        var info = candidate.descriptor().info();
        if (builtIn.contains(info.id())) {
            return new Inspection(jar, info, tr("plugins.builtInId", info.id()));
        }
        var problem = candidate.descriptor().apiProblem();
        if (problem.isEmpty()) {
            try {
                problem = versions.check(jar).orElse("");
            } catch (IOException e) {
                problem = tr("plugins.unreadable", jar, e.getMessage());
            }
        }
        return new Inspection(jar, info, problem);
    }

    /**
     * Copies the JAR among the installed plugins, named after its id, in place of an earlier version.
     *
     * @return where it was copied
     */
    public Path install(Inspection inspection) throws IOException {
        if (!inspection.installable()) {
            throw new IllegalArgumentException(inspection.problem());
        }
        Files.createDirectories(folder, OwnerOnly.directory());
        var target = folder.resolve(inspection.info().id() + ".jar");
        var temporary = Files.createTempFile(folder, inspection.info().id(), ".tmp");
        try {
            Files.copy(inspection.jar(), temporary, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
        return target;
    }

    /** Whether installing would replace a plugin installed before. */
    public boolean replaces(Inspection inspection) {
        return inspection.info() != null && Files.exists(folder.resolve(inspection.info().id() + ".jar"));
    }
}
