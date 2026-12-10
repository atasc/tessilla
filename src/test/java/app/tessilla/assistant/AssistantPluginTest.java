package app.tessilla.assistant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AssistantPluginTest {

    private static final Path SOURCES = Path.of("plugins/assistant/src/main/java");
    private static final Path TEXTS = Path.of("plugins/assistant/src/main/resources/tessilla-plugin/assistant");
    private static final Pattern KEY = Pattern.compile("\"(claude(?:Code|Pane)\\.\\w+|command\\.\\w+)\"");

    @TempDir
    Path state;

    @Test
    void movesTheHistoryOfTessillaAndDeletesTheOldConfigurations() throws Exception {
        var plugin = Files.createDirectories(state.resolve("plugins/assistant"));
        Files.writeString(state.resolve("claude-history.json"), "[\"df -h\"]");
        Files.writeString(state.resolve("claude-mcp.json"), "token");
        Files.writeString(state.resolve("claude-panel-mcp.json"), "token");
        AssistantPlugin.moveOldFiles(plugin);
        assertEquals(List.of("df -h"), new History(plugin.resolve("history.json"), (_, _) -> { }).entries());
        assertFalse(Files.exists(state.resolve("claude-history.json")));
        assertFalse(Files.exists(state.resolve("claude-mcp.json")));
        assertFalse(Files.exists(state.resolve("claude-panel-mcp.json")));

        // A history of the plugin is never replaced.
        Files.writeString(state.resolve("claude-history.json"), "[\"old\"]");
        AssistantPlugin.moveOldFiles(plugin);
        assertEquals(List.of("df -h"), new History(plugin.resolve("history.json"), (_, _) -> { }).entries());
        AssistantPlugin.moveOldFiles(Files.createDirectories(state.resolve("other/plugins/assistant")));
    }

    @Test
    void bothLanguagesHaveTheSameTextsAndEveryUsedOneExists() throws Exception {
        var italian = load("it");
        var english = load("en");
        assertEquals(new TreeSet<>(italian.stringPropertyNames()), new TreeSet<>(english.stringPropertyNames()));
        var used = new TreeSet<String>();
        try (var files = Files.walk(SOURCES)) {
            for (var file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                KEY.matcher(Files.readString(file)).results().forEach(found -> used.add(found.group(1)));
            }
        }
        var missing = new TreeSet<>(used);
        missing.removeAll(italian.stringPropertyNames());
        assertEquals(new TreeSet<String>(), missing, "missing texts");
        var unused = new TreeSet<>(italian.stringPropertyNames());
        unused.removeAll(used);
        assertEquals(new TreeSet<String>(), unused, "unused texts");
    }

    @Test
    void readsItsTextsInTheLanguageOfTheSystem() {
        assertEquals(Locale.ITALIAN.getLanguage(), Locale.getDefault().getLanguage());
        assertEquals("Chatta con Claude", Strings.tr("command.toggle"));
        assertEquals("Claude Code si è fermato (codice 3).", Strings.tr("claudePane.exited", 3));
        assertEquals("no.such.key", Strings.tr("no.such.key"));
    }

    private static Properties load(String language) throws Exception {
        var texts = new Properties();
        try (var reader = Files.newBufferedReader(TEXTS.resolve("messages_" + language + ".properties"), UTF_8)) {
            texts.load(reader);
        }
        assertTrue(texts.stringPropertyNames().size() > 10);
        return texts;
    }
}
