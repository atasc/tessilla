package app.tessilla.workspace;

import app.tessilla.layout.Geometry;
import app.tessilla.layout.PaneId;
import app.tessilla.layout.Rect;
import app.tessilla.layout.Side;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SavedWorkspaceTest {

    @TempDir
    Path directory;

    private final List<String> sessions = new ArrayList<>();
    private final SavedWorkspace.Panes panes = new SavedWorkspace.Panes() {
        private long lastId = 100;

        @Override
        public PaneId newPane(String session) {
            sessions.add(session);
            return new PaneId(++lastId);
        }

        @Override
        public TabId newTab() {
            return new TabId(++lastId);
        }
    };

    private final Workspace workspace = Workspace.EMPTY
            .addTab(new TabId(1), new PaneId(1))
            .splitPane(new PaneId(1), Side.RIGHT, new PaneId(2))
            .splitPane(new PaneId(2), Side.BOTTOM, new PaneId(3))
            .resize(new TabId(1), List.of(), 0, 0.123)
            .rename(new TabId(1), "server")
            .focus(new PaneId(2))
            .addTab(new TabId(2), new PaneId(4))
            .select(new TabId(1))
            .toggleMaximized(new PaneId(2));

    @Test
    void survivesSavingAndLoading() throws Exception {
        var file = directory.resolve("state/layout.json");
        try (var store = new LayoutStore(file)) {
            assertTrue(store.load().isEmpty());
            store.save(List.of(SavedWorkspace.of(workspace, pane -> "session-" + pane.value())));
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));

            var restored = store.load().getFirst().restore(panes);
            assertEquals(List.of("session-1", "session-2", "session-3", "session-4"), sessions);
            var first = restored.selectedTab().orElseThrow();
            assertEquals("server", first.name());
            assertEquals(1, first.root().panes().toList().indexOf(first.focused()));
            assertFalse(first.maximized());
            assertEquals(areas(workspace.tabs().getFirst()), areas(first));
            assertEquals(2, restored.tabs().size());

            store.save(List.of(SavedWorkspace.of(Workspace.EMPTY, _ -> "")));
            assertEquals(Workspace.EMPTY, store.load().getFirst().restore(panes));
            store.clear();
            assertFalse(Files.exists(file));
        }
    }

    private static List<Rect> areas(TabState tab) {
        var areas = Geometry.compute(tab.root(), new Rect(0, 0, 1, 1), 0).panes();
        return tab.root().panes().map(areas::get).toList();
    }

    @Test
    void keepsEveryWindowUpToTheLimit() throws Exception {
        var file = directory.resolve("layout.json");
        var first = SavedWorkspace.of(workspace, _ -> "local");
        var second = SavedWorkspace.of(Workspace.EMPTY.addTab(new TabId(9), new PaneId(9)), _ -> "other");
        try (var store = new LayoutStore(file)) {
            store.save(List.of(first, second));
            assertEquals(List.of(first, second), store.load());

            store.save(java.util.Collections.nCopies(LayoutStore.MAX_WINDOWS + 1, second));
            assertEquals(LayoutStore.MAX_WINDOWS, store.load().size());
        }
    }

    @Test
    void onlyTheFirstInstanceUsesTheFile() throws Exception {
        var file = directory.resolve("layout.json");
        var saved = SavedWorkspace.of(workspace, _ -> "local");
        try (var first = new LayoutStore(file)) {
            first.save(List.of(saved));
            try (var second = new LayoutStore(file)) {
                assertFalse(second.isOwner());
                assertTrue(second.load().isEmpty());
                second.save(List.of(SavedWorkspace.of(Workspace.EMPTY, _ -> "")));
                second.clear();
            }
            assertTrue(first.isOwner());
            assertEquals(List.of(saved), first.load());
        }
        try (var next = new LayoutStore(file)) {
            assertTrue(next.isOwner());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "null", "{\"version\":3}", "{\"version\":4}",
            "{\"version\":3,\"windows\":[null]}", "{\"version\":3,\"other\":1}",
            // The formats of the versions before the windows could be more than one.
            "{\"version\":1,\"workspace\":{\"tabs\":[{\"name\":\"\",\"root\":{\"session\":\"a\"},"
                    + "\"focused\":0}],\"selected\":0}}",
            "{\"version\":2,\"workspace\":null,\"windows\":[]}"})
    void ignoresFilesThatCannotBeRead(String contents) throws Exception {
        var file = Files.writeString(directory.resolve("layout.json"), contents);
        try (var store = new LayoutStore(file)) {
            assertTrue(store.load().isEmpty());
            store.save(List.of(SavedWorkspace.of(workspace, _ -> "local")));
            assertEquals(1, store.load().size());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "{\"tabs\":[null],\"selected\":0}",
            "{\"tabs\":[{\"name\":\"a\",\"root\":{\"session\":\"local\"},\"focused\":3}],\"selected\":0}",
            "{\"tabs\":[{\"name\":\"a\",\"root\":{\"session\":\"local\"},\"focused\":0}],\"selected\":5}",
            "{\"tabs\":[{\"root\":{\"session\":\"local\"},\"focused\":0}],\"selected\":0}",
            "{\"tabs\":[{\"name\":\"a\",\"root\":{},\"focused\":0}],\"selected\":0}",
            "{\"tabs\":[{\"name\":\"a\",\"root\":{\"axis\":\"VERTICAL\",\"children\":[]},\"focused\":0}],\"selected\":0}",
            "{\"tabs\":[{\"name\":\"a\",\"root\":{\"children\":[{\"weight\":0.5,\"node\":{\"session\":\"a\"}},"
                    + "{\"weight\":0.5,\"node\":{\"session\":\"b\"}}]},\"focused\":0}],\"selected\":0}",
            "{\"tabs\":[{\"name\":\"a\",\"root\":{\"axis\":\"VERTICAL\",\"children\":["
                    + "{\"weight\":0.9,\"node\":{\"session\":\"a\"}},"
                    + "{\"weight\":0.9,\"node\":{\"session\":\"b\"}}]},\"focused\":0}],\"selected\":0}"})
    void refusesInvalidArrangements(String workspaceJson) throws Exception {
        var file = Files.writeString(directory.resolve("layout.json"),
                "{\"version\":3,\"windows\":[" + workspaceJson + "]}");
        try (var store = new LayoutStore(file)) {
            var saved = store.load();
            assertTrue(saved.isEmpty() || assertThrows(IllegalArgumentException.class,
                    () -> saved.getFirst().restore(panes)) != null);
        }
    }

    @Test
    void refusesTooManyPanesOrLevels() {
        var leaf = new SavedWorkspace.Node("local", null, null);
        var tab = new SavedWorkspace.Tab("", leaf, 0);
        var many = new SavedWorkspace(java.util.Collections.nCopies(SavedWorkspace.MAX_PANES + 1, tab), 0);
        assertThrows(IllegalArgumentException.class, () -> many.restore(panes));
        var deep = leaf;
        for (int i = 0; i < 1_000; i++) {
            deep = new SavedWorkspace.Node(null, null, List.of(new SavedWorkspace.Part(1, deep)));
        }
        var nested = new SavedWorkspace(List.of(new SavedWorkspace.Tab("", deep, 0)), 0);
        assertThrows(IllegalArgumentException.class, () -> nested.restore(panes));
        assertTrue(sessions.isEmpty(), "nothing may be created before the checks");
    }
}
