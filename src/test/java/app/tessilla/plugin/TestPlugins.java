package app.tessilla.plugin;

import app.tessilla.plugin.api.PluginApi;
import app.tessilla.plugin.api.PluginStore;

import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Real plugins, compiled while the tests run, so that their classes are not on the class path of the tests. */
final class TestPlugins {

    private TestPlugins() {
    }

    /** For the plugins that must not write in the folders of the user. */
    static PluginStore noStore(String id) {
        return new PluginStore() {
            @Override
            public Path configFolder() {
                throw new UnsupportedOperationException();
            }

            @Override
            public Path stateFolder() {
                throw new UnsupportedOperationException();
            }

            @Override
            public Path cacheFolder() {
                throw new UnsupportedOperationException();
            }

            @Override
            public void writePrivately(Path file, byte[] contents) {
                throw new UnsupportedOperationException();
            }
        };
    }

    /** The descriptor of a plugin whose class is {@code demo.<id>.Plugin}. */
    static String descriptor(String id) {
        return "id=" + id + "\nname=Plugin " + id + "\nversion=1.0.0\napi=" + PluginApi.VERSION
                + "\nclass=" + className(id) + "\n";
    }

    static String className(String id) {
        return "demo." + id.replace('-', '_') + ".Plugin";
    }

    /** A plugin that reports its start and stop, and runs {@code onStart} when it starts. */
    static String source(String id, String onStart) {
        return """
                package demo.%s;

                import app.tessilla.plugin.PluginEvents;
                import app.tessilla.plugin.api.PluginContext;
                import app.tessilla.plugin.api.TessillaPlugin;

                public class Plugin implements TessillaPlugin {

                    @Override
                    public void start(PluginContext context) throws Exception {
                        PluginEvents.add(context.plugin().id() + " started");
                        %s
                    }

                    @Override
                    public void stop() {
                        PluginEvents.add("%s stopped");
                    }
                }
                """.formatted(id.replace('-', '_'), onStart, id);
    }

    static Path jar(Path folder, String id) {
        return jar(folder.resolve(id + ".jar"), descriptor(id), className(id), source(id, ""), false);
    }

    /**
     * @param descriptor null for a JAR without one
     * @param preview    whether to mark the classes as using preview features, as javac does
     */
    static Path jar(Path jar, String descriptor, String className, String source, boolean preview) {
        return jar(jar, descriptor, className, source, preview, Map.of());
    }

    /** @param resources more files of the JAR, by their name */
    static Path jar(Path jar, String descriptor, String className, String source, boolean preview,
                    Map<String, String> resources) {
        try {
            var classes = compile(jar.getParent().resolve(jar.getFileName() + ".build"), className, source);
            Files.createDirectories(jar.getParent());
            try (var output = new JarOutputStream(Files.newOutputStream(jar))) {
                if (descriptor != null) {
                    output.putNextEntry(new JarEntry(PluginApi.DESCRIPTOR));
                    output.write(descriptor.getBytes(UTF_8));
                }
                for (var resource : resources.entrySet()) {
                    output.putNextEntry(new JarEntry(resource.getKey()));
                    output.write(resource.getValue().getBytes(UTF_8));
                }
                try (var files = Files.walk(classes)) {
                    for (var file : files.filter(Files::isRegularFile).toList()) {
                        output.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                        var bytes = Files.readAllBytes(file);
                        if (preview) {
                            bytes[4] = (byte) 0xFF;
                            bytes[5] = (byte) 0xFF;
                        }
                        output.write(bytes);
                    }
                }
            }
            return jar;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A plugin as a build leaves it: its classes and its descriptor in a folder. */
    static Path folder(Path folder, String id) throws IOException {
        compile(folder, className(id), source(id, ""));
        var descriptor = folder.resolve(PluginApi.DESCRIPTOR);
        Files.createDirectories(descriptor.getParent());
        Files.writeString(descriptor, descriptor(id));
        return folder;
    }

    private static Path compile(Path output, String className, String source) throws IOException {
        var sources = output.resolveSibling(output.getFileName() + ".src");
        var file = sources.resolve(className.replace('.', '/') + ".java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        Files.createDirectories(output);
        var errors = new ByteArrayOutputStream();
        int result = ToolProvider.getSystemJavaCompiler().run(null, OutputStream.nullOutputStream(), errors,
                "--release", "27", "-proc:none", "-classpath", System.getProperty("java.class.path"),
                // JavaFX, which the API uses, is on the module path of the tests.
                "--module-path", System.getProperty("jdk.module.path"), "--add-modules", "javafx.controls",
                "-d", output.toString(), file.toString());
        assertEquals(0, result, errors.toString(UTF_8));
        return output;
    }

    /**
     * The class loader of the tests, without the built-in plugins it may hold, and with these JARs as
     * built-in ones.
     */
    static ClassLoader application(Path... builtIn) {
        var withoutPlugins = new ClassLoader(TestPlugins.class.getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                return name.equals(PluginApi.DESCRIPTOR) ? Collections.emptyEnumeration() : super.getResources(name);
            }
        };
        var urls = List.of(builtIn).stream().map(path -> {
            try {
                return path.toUri().toURL();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }).toArray(URL[]::new);
        return new java.net.URLClassLoader(urls, withoutPlugins);
    }
}
