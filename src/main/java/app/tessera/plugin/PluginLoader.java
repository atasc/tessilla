package app.tessera.plugin;

import app.tessera.plugin.api.PluginApi;
import app.tessera.storage.UserDirectories;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.jar.JarFile;

import static app.tessera.i18n.Texts.tr;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Finds the plugins: the built-in ones on the class path of Tessera, then the external ones, in
 * {@link #defaultFolder()} and in the places listed in {@value #PATH_VARIABLE}. A place is a JAR, a
 * folder of JARs, or the folder of the classes of one plugin, as a build writes them.
 */
public final class PluginLoader {

    /** Places of plugins being developed, separated as in the class path. */
    public static final String PATH_VARIABLE = "TESSERA_PLUGINS";

    /**
     * A plugin found, not yet loaded.
     *
     * @param source     the JAR or folder; for a built-in plugin, the one that holds its descriptor
     * @param descriptor null when it cannot be read, and then {@code problem} says why
     */
    record Candidate(Path source, boolean builtIn, PluginDescriptor descriptor, String problem) {

        static Candidate of(Path source, boolean builtIn, Properties entries) {
            try {
                return new Candidate(source, builtIn, PluginDescriptor.parse(entries, builtIn), null);
            } catch (IllegalArgumentException e) {
                return invalid(source, builtIn, e.getMessage());
            }
        }

        static Candidate invalid(Path source, boolean builtIn, String problem) {
            return new Candidate(source, builtIn, null, problem);
        }
    }

    private final ClassLoader application;
    private final List<Path> places;

    /**
     * @param application finds the built-in plugins, and is the parent of the class loaders of the
     *                    others: they share its classes, among them the API and JavaFX
     * @param places      where the external plugins are, in order of precedence
     */
    public PluginLoader(ClassLoader application, List<Path> places) {
        this.application = application;
        this.places = List.copyOf(places);
    }

    public static PluginLoader ofUser() {
        var places = new ArrayList<Path>();
        places.add(defaultFolder());
        places.addAll(paths(System.getenv(PATH_VARIABLE)));
        return new PluginLoader(PluginLoader.class.getClassLoader(), places);
    }

    /** Where the plugins that the user installs go. */
    public static Path defaultFolder() {
        return UserDirectories.data().resolve("plugins");
    }

    /** The places in the value of {@value #PATH_VARIABLE}, which may be missing. */
    static List<Path> paths(String value) {
        if (value == null) {
            return List.of();
        }
        var paths = new ArrayList<Path>();
        for (var part : value.split(File.pathSeparator)) {
            if (!part.isBlank()) {
                paths.add(Path.of(UserDirectories.expandTilde(part.strip())));
            }
        }
        return paths;
    }

    List<Candidate> builtIn() {
        var found = new ArrayList<Candidate>();
        try {
            for (var url : Collections.list(application.getResources(PluginApi.DESCRIPTOR))) {
                var source = sourceOf(url);
                try (var input = url.openStream()) {
                    found.add(Candidate.of(source, true, read(input)));
                } catch (IOException e) {
                    found.add(Candidate.invalid(source, true, tr("plugins.unreadable", source, e.getMessage())));
                }
            }
        } catch (IOException e) {
            // The class path cannot be listed: there is nothing to report the problem on.
            throw new IllegalStateException(e);
        }
        return found;
    }

    List<Candidate> external() {
        var found = new ArrayList<Candidate>();
        for (var place : places) {
            if (Files.isRegularFile(place)) {
                found.add(readJar(place));
            } else if (Files.isRegularFile(place.resolve(PluginApi.DESCRIPTOR))) {
                found.add(readFolder(place));
            } else if (Files.isDirectory(place)) {
                try (var files = Files.list(place)) {
                    files.filter(file -> file.getFileName().toString().endsWith(".jar")).sorted()
                            .map(this::readJar).forEach(found::add);
                } catch (IOException e) {
                    found.add(Candidate.invalid(place, false, tr("plugins.unreadable", place, e.getMessage())));
                }
            }
        }
        return found;
    }

    /** The class loader of a plugin: that of Tessera for a built-in one, otherwise a new one. */
    ClassLoader open(Candidate candidate) throws IOException {
        if (candidate.builtIn()) {
            return application;
        }
        var url = candidate.source().toUri().toURL();
        return new URLClassLoader(candidate.descriptor().info().id(), new URL[]{url}, application);
    }

    private Candidate readJar(Path jar) {
        try (var file = new JarFile(jar.toFile())) {
            var entry = file.getJarEntry(PluginApi.DESCRIPTOR);
            if (entry == null) {
                return Candidate.invalid(jar, false, tr("plugins.noDescriptor", PluginApi.DESCRIPTOR));
            }
            try (var input = file.getInputStream(entry)) {
                return Candidate.of(jar, false, read(input));
            }
        } catch (IOException e) {
            return Candidate.invalid(jar, false, tr("plugins.unreadable", jar, e.getMessage()));
        }
    }

    private Candidate readFolder(Path folder) {
        try (var input = Files.newInputStream(folder.resolve(PluginApi.DESCRIPTOR))) {
            return Candidate.of(folder, false, read(input));
        } catch (IOException e) {
            return Candidate.invalid(folder, false, tr("plugins.unreadable", folder, e.getMessage()));
        }
    }

    private static Properties read(InputStream input) throws IOException {
        var entries = new Properties();
        entries.load(new InputStreamReader(input, UTF_8));
        return entries;
    }

    /** The JAR or folder that holds a resource. */
    private static Path sourceOf(URL url) {
        try {
            var text = url.toString();
            if (text.startsWith("jar:")) {
                return Path.of(URI.create(text.substring(4, text.indexOf("!/"))));
            }
            // The descriptor is two levels below the root: META-INF/tessera-plugin.properties.
            return Path.of(url.toURI()).getParent().getParent();
        } catch (URISyntaxException | IllegalArgumentException | java.nio.file.FileSystemNotFoundException e) {
            return Path.of(url.toString());
        }
    }
}
