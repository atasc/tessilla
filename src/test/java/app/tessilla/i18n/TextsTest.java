package app.tessilla.i18n;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TextsTest {

    private static final Path SOURCES = Path.of("src/main/java");
    private static final Path RESOURCES = Path.of("src/main/resources/app/tessilla/i18n");
    private static final Pattern VALUE = Pattern.compile("\\{\\d}");
    private static final Pattern LITERAL = Pattern.compile("\"([a-z]\\w*\\.\\w+)\"");
    private static final Pattern USE = Pattern.compile("\\btr\\(\\s*\"([^\"]+)\"");

    @Test
    void bothLanguagesHaveTheSameTextsWithTheSameValues() {
        var italian = Texts.load(Locale.ITALIAN);
        var english = Texts.load(Locale.ENGLISH);
        assertEquals(new TreeSet<>(italian.stringPropertyNames()), new TreeSet<>(english.stringPropertyNames()));
        for (var key : italian.stringPropertyNames()) {
            assertFalse(italian.getProperty(key).isBlank(), key);
            assertFalse(english.getProperty(key).isBlank(), key);
            assertEquals(values(italian.getProperty(key)), values(english.getProperty(key)), key);
        }
    }

    /** Otherwise, the last one silently wins. */
    @Test
    void noKeyIsRepeated() throws IOException {
        for (var name : List.of("messages_it.properties", "messages_en.properties")) {
            var seen = new HashSet<String>();
            for (var line : Files.readAllLines(RESOURCES.resolve(name))) {
                if (!line.isBlank() && !line.startsWith("#")) {
                    assertTrue(seen.add(line.substring(0, line.indexOf('=')).strip()), name + ": " + line);
                }
            }
        }
    }

    @Test
    void everyTextExistsAndIsUsed() throws IOException {
        var keys = Texts.load(Locale.ITALIAN).stringPropertyNames();
        var literals = new HashSet<String>();
        var missing = new TreeSet<String>();
        for (var source : sources()) {
            var code = Files.readString(source);
            LITERAL.matcher(code).results().forEach(found -> literals.add(found.group(1)));
            USE.matcher(code).results().map(found -> found.group(1))
                    .filter(key -> !keys.contains(key)).forEach(missing::add);
        }
        assertEquals(Set.of(), missing, "missing texts");
        var unused = new TreeSet<>(keys);
        unused.removeAll(literals);
        assertEquals(Set.of(), unused, "unused texts");
    }

    @Test
    void valuesAreNeverChanged() {
        Texts.use(Language.ENGLISH);
        try {
            assertEquals("The font size must be between 8 and 40", Texts.tr("settings.fontSizeRange", 8, 40));
            // A value can look like another one, and apostrophes and numbers stay as they are.
            assertEquals("{1} is assigned to both \"l'host\" and \"12345\"",
                    Texts.tr("settings.sharedShortcut", "{1}", "l'host", 12345));
            assertEquals("no.such.key", Texts.tr("no.such.key"));
            assertEquals("System", Language.SYSTEM.label());
        } finally {
            Texts.use(Language.SYSTEM);
        }
        assertEquals("Sistema", Language.SYSTEM.label());
        assertEquals("it", Locale.getDefault().getLanguage());
    }

    private static List<String> values(String text) {
        return VALUE.matcher(text).results().map(found -> found.group()).sorted().toList();
    }

    private static List<Path> sources() throws IOException {
        try (var files = Files.walk(SOURCES)) {
            return files.filter(file -> file.toString().endsWith(".java")).collect(Collectors.toList());
        }
    }
}
