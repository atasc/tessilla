package app.tessilla.plugin;

import app.tessilla.plugin.PluginStatus.State;
import app.tessilla.plugin.api.PluginApi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static app.tessilla.i18n.Texts.tr;
import static app.tessilla.plugin.TestPlugins.className;
import static app.tessilla.plugin.TestPlugins.descriptor;
import static app.tessilla.plugin.TestPlugins.source;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginHostTest {

    @TempDir
    Path folder;

    private Path installed;

    @BeforeEach
    void setUp() {
        installed = folder.resolve("plugins");
        PluginEvents.takeAll();
    }

    @Test
    void startsTheExternalPluginsInTheOrderOfTheirIdsAndStopsThemInReverse() {
        TestPlugins.jar(installed, "beta");
        TestPlugins.jar(installed, "alpha");
        var host = host(Set.of(), false, installed);
        host.start();
        assertEquals(List.of("alpha started", "beta started"), PluginEvents.takeAll());
        var alpha = status(host, "alpha");
        assertEquals(State.ACTIVE, alpha.state());
        assertEquals("Plugin alpha", alpha.name());
        assertEquals("1.0.0", alpha.version());
        assertFalse(alpha.builtIn());
        assertEquals(installed.resolve("alpha.jar"), alpha.source());
        host.stop();
        assertEquals(List.of("beta stopped", "alpha stopped"), PluginEvents.takeAll());
    }

    @Test
    void startsTheBuiltInPluginsFirstAndTheyWinOverExternalOnesWithTheSameId() {
        var builtIn = TestPlugins.jar(folder.resolve("app"), "zeta");
        TestPlugins.jar(installed, "alpha");
        TestPlugins.jar(installed, "zeta");
        var host = host(TestPlugins.application(builtIn), Set.of(), false, installed);
        host.start();
        assertEquals(List.of("zeta started", "alpha started"), PluginEvents.takeAll());
        var statuses = host.plugins();
        assertEquals(List.of("zeta", "alpha", "zeta"), statuses.stream().map(PluginStatus::id).toList());
        assertTrue(statuses.getFirst().builtIn());
        assertEquals(builtIn, statuses.getFirst().source());
        assertEquals(State.ACTIVE, statuses.getFirst().state());
        assertEquals(State.DUPLICATE, statuses.getLast().state());
        assertEquals(tr("plugins.duplicate", builtIn), statuses.getLast().problem());
    }

    @Test
    void theFirstPlaceWins() {
        var first = folder.resolve("first");
        var second = folder.resolve("second");
        TestPlugins.jar(first, "alpha");
        TestPlugins.jar(second, "alpha");
        var host = host(Set.of(), false, first, second);
        host.start();
        assertEquals(List.of("alpha started"), PluginEvents.takeAll());
        assertEquals(List.of(first.resolve("alpha.jar"), second.resolve("alpha.jar")),
                host.plugins().stream().map(PluginStatus::source).toList());
        assertEquals(State.DUPLICATE, host.plugins().getLast().state());
    }

    @Test
    void loadsAPluginFromAJarOrFromTheFolderOfItsClasses() throws Exception {
        var jar = TestPlugins.jar(folder.resolve("loose"), "alpha");
        var classes = TestPlugins.folder(folder.resolve("build"), "beta");
        var host = host(Set.of(), false, jar, classes, folder.resolve("missing"));
        host.start();
        assertEquals(List.of("alpha started", "beta started"), PluginEvents.takeAll());
        assertEquals(classes, status(host, "beta").source());
    }

    @Test
    void leavesOutTheDisabledPlugins() {
        TestPlugins.jar(installed, "alpha");
        TestPlugins.jar(installed, "beta");
        var host = host(Set.of("alpha"), false, installed);
        host.start();
        assertEquals(List.of("beta started"), PluginEvents.takeAll());
        assertEquals(State.DISABLED, status(host, "alpha").state());
        assertEquals("", status(host, "alpha").problem());
    }

    @Test
    void inSafeModeOnlyTheBuiltInPluginsStart() {
        var builtIn = TestPlugins.jar(folder.resolve("app"), "zeta");
        TestPlugins.jar(installed, "alpha");
        var host = host(TestPlugins.application(builtIn), Set.of(), true, installed);
        host.start();
        assertEquals(List.of("zeta started"), PluginEvents.takeAll());
        assertEquals(State.SAFE_MODE, status(host, "alpha").state());
    }

    @Test
    void leavesOutThePluginsMadeForAnotherVersionOfTheApi() {
        var newer = PluginApi.MAJOR + "." + (PluginApi.MINOR + 1);
        var nextMajor = (PluginApi.MAJOR + 1) + ".0";
        for (var api : List.of(newer, nextMajor)) {
            TestPlugins.jar(installed.resolve("api-" + api + ".jar"),
                    descriptor("v" + api.replace('.', '-')).replace("api=" + PluginApi.VERSION, "api=" + api),
                    className("v" + api.replace('.', '-')), source("v" + api.replace('.', '-'), ""), false);
        }
        var host = host(Set.of(), false, installed);
        host.start();
        assertEquals(List.of(), PluginEvents.takeAll());
        for (var status : host.plugins()) {
            assertEquals(State.INCOMPATIBLE, status.state());
        }
        assertEquals(tr("plugins.apiMismatch", nextMajor, PluginApi.VERSION),
                status(host, "v" + nextMajor.replace('.', '-')).problem());
    }

    @Test
    void leavesOutThePluginsWithPreviewClasses() {
        TestPlugins.jar(installed.resolve("alpha.jar"), descriptor("alpha"), className("alpha"), source("alpha", ""),
                true);
        var host = host(Set.of(), false, installed);
        host.start();
        assertEquals(List.of(), PluginEvents.takeAll());
        var alpha = status(host, "alpha");
        assertEquals(State.INCOMPATIBLE, alpha.state());
        assertEquals(tr("plugins.previewClasses", "demo/alpha/Plugin.class"), alpha.problem());
    }

    @Test
    void leavesOutThePluginsCompiledForALaterJava() {
        TestPlugins.jar(installed, "alpha");
        var host = new PluginHost(new PluginLoader(TestPlugins.application(), List.of(installed)), Set.of(), false,
                new ClassVersions(21), AppServices.NONE, TestPlugins::noStore);
        host.start();
        assertEquals(List.of(), PluginEvents.takeAll());
        assertEquals(tr("plugins.newerJava", "demo/alpha/Plugin.class", 27, 21), status(host, "alpha").problem());
    }

    @Test
    void aPluginThatFailsIsLeftOutAndTheOthersStart() {
        TestPlugins.jar(installed.resolve("alpha.jar"), descriptor("alpha"), className("alpha"),
                source("alpha", "throw new IllegalStateException(\"boom\");"), false);
        TestPlugins.jar(installed, "beta");
        var host = host(Set.of(), false, installed);
        host.start();
        assertEquals(List.of("alpha started", "beta started"), PluginEvents.takeAll());
        var alpha = status(host, "alpha");
        assertEquals(State.FAILED, alpha.state());
        assertEquals(tr("plugins.failed", "IllegalStateException: boom"), alpha.problem());
        host.stop();
        // A plugin that did not start is not stopped.
        assertEquals(List.of("beta stopped"), PluginEvents.takeAll());
    }

    @Test
    void reportsAClassThatIsMissingOrIsNotAPlugin() {
        TestPlugins.jar(installed.resolve("missing.jar"),
                descriptor("missing").replace(className("missing"), "demo.missing.Other"),
                className("missing"), source("missing", ""), false);
        TestPlugins.jar(installed.resolve("other.jar"), descriptor("other"), className("other"),
                "package demo.other; public class Plugin {}", false);
        TestPlugins.jar(installed.resolve("broken.jar"), descriptor("broken"), className("broken"), """
                package demo.broken;
                public class Plugin implements app.tessilla.plugin.api.TessillaPlugin {
                    public Plugin() { throw new UnsupportedOperationException("no"); }
                    public void start(app.tessilla.plugin.api.PluginContext context) {}
                }
                """, false);
        var host = host(Set.of(), false, installed);
        host.start();
        assertEquals(tr("plugins.failed", "ClassNotFoundException: demo.missing.Other"),
                status(host, "missing").problem());
        assertEquals(tr("plugins.notAPlugin", "demo.other.Plugin"), status(host, "other").problem());
        assertEquals(tr("plugins.failed", "UnsupportedOperationException: no"), status(host, "broken").problem());
        host.plugins().forEach(status -> assertEquals(State.FAILED, status.state()));
    }

    @Test
    void reportsTheDescriptorsThatAreMissingOrWrong() throws Exception {
        TestPlugins.jar(installed.resolve("none.jar"), null, className("none"), source("none", ""), false);
        TestPlugins.jar(installed.resolve("noclass.jar"), descriptor("noclass").replaceAll("class=.*\n", ""),
                className("noclass"), source("noclass", ""), false);
        TestPlugins.jar(installed.resolve("upper.jar"), descriptor("upper").replace("id=upper", "id=Upper"),
                className("upper"), source("upper", ""), false);
        TestPlugins.jar(installed.resolve("api.jar"), descriptor("api").replace("api=" + PluginApi.VERSION, "api=1"),
                className("api"), source("api", ""), false);
        Files.writeString(installed.resolve("garbage.jar"), "not a JAR");
        var host = host(Set.of(), false, installed);
        host.start();
        assertEquals(List.of(), PluginEvents.takeAll());
        assertEquals(tr("plugins.noDescriptor", PluginApi.DESCRIPTOR), status(host, "none.jar").problem());
        assertEquals(tr("plugins.missingEntry", "class"), status(host, "noclass.jar").problem());
        assertEquals(tr("plugins.invalidId", "Upper"), status(host, "upper.jar").problem());
        assertEquals(tr("plugins.invalidApi", "1"), status(host, "api.jar").problem());
        assertTrue(status(host, "garbage.jar").problem().startsWith(
                tr("plugins.unreadable", installed.resolve("garbage.jar"), "")));
        host.plugins().forEach(status -> assertEquals(State.INVALID, status.state()));
    }

    @Test
    void startsOnlyOnce() {
        var host = host(Set.of(), false, installed);
        host.start();
        assertThrows(IllegalStateException.class, host::start);
    }

    @Test
    void readsThePlacesOfTheVariable() {
        var separator = File.pathSeparator;
        assertEquals(List.of(), PluginLoader.paths(null));
        assertEquals(List.of(Path.of("/a"), Path.of(System.getProperty("user.home"), "b")),
                PluginLoader.paths("/a" + separator + " " + separator + "~/b"));
    }

    private static PluginHost host(Set<String> disabled, boolean safeMode, Path... places) {
        return host(TestPlugins.application(), disabled, safeMode, places);
    }

    private static PluginHost host(ClassLoader application, Set<String> disabled, boolean safeMode, Path... places) {
        return new PluginHost(new PluginLoader(application, List.of(places)), disabled, safeMode,
                ClassVersions.current(), AppServices.NONE, TestPlugins::noStore);
    }

    private static PluginStatus status(PluginHost host, String id) {
        return host.plugins().stream().filter(status -> status.id().equals(id)).findFirst().orElseThrow();
    }
}
