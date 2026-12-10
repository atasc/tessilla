package app.tessilla.plugin;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

import static app.tessilla.i18n.Texts.tr;

/**
 * Finds the classes that this Java cannot load, before any of them is: those compiled for a later
 * Java, and those that use preview features, which load only on the Java that compiled them.
 */
final class ClassVersions {

    private static final int MAGIC = 0xCAFEBABE;
    /** The minor version of classes that use preview features. */
    private static final int PREVIEW = 0xFFFF;
    /** Java 1.0 had version 44, and each feature release adds one. */
    private static final int JAVA_OFFSET = 44;
    /** Classes for later Javas in a multi-release JAR, which this one ignores. */
    private static final Pattern VERSIONED = Pattern.compile("META-INF/versions/(\\d+)/.*");

    private final int feature;

    ClassVersions(int feature) {
        this.feature = feature;
    }

    static ClassVersions current() {
        return new ClassVersions(Runtime.version().feature());
    }

    /** The first problem in a JAR or in a folder of classes. */
    Optional<String> check(Path source) throws IOException {
        return Files.isDirectory(source) ? checkFolder(source) : checkJar(source);
    }

    private Optional<String> checkJar(Path jar) throws IOException {
        try (var file = new JarFile(jar.toFile())) {
            for (var entries = file.entries(); entries.hasMoreElements(); ) {
                var entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().endsWith(".class") || ignored(entry.getName())) {
                    continue;
                }
                try (var input = file.getInputStream(entry)) {
                    var problem = check(entry.getName(), input);
                    if (problem.isPresent()) {
                        return problem;
                    }
                }
            }
        }
        return Optional.empty();
    }

    private Optional<String> checkFolder(Path folder) throws IOException {
        try (var files = Files.walk(folder)) {
            for (var file : (Iterable<Path>) files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".class"))::iterator) {
                var name = folder.relativize(file).toString().replace(file.getFileSystem().getSeparator(), "/");
                if (ignored(name)) {
                    continue;
                }
                try (var input = Files.newInputStream(file)) {
                    var problem = check(name, input);
                    if (problem.isPresent()) {
                        return problem;
                    }
                }
            }
        }
        return Optional.empty();
    }

    private boolean ignored(String name) {
        var versioned = VERSIONED.matcher(name);
        return versioned.matches() && Integer.parseInt(versioned.group(1)) > feature;
    }

    private Optional<String> check(String name, InputStream input) throws IOException {
        var data = new DataInputStream(input);
        if (data.readInt() != MAGIC) {
            throw new IOException(tr("plugins.notAClass", name));
        }
        int minor = data.readUnsignedShort();
        int major = data.readUnsignedShort();
        if (minor == PREVIEW) {
            return Optional.of(tr("plugins.previewClasses", name));
        }
        if (major - JAVA_OFFSET > feature) {
            return Optional.of(tr("plugins.newerJava", name, major - JAVA_OFFSET, feature));
        }
        return Optional.empty();
    }
}
