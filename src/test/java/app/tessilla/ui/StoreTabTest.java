package app.tessilla.ui;

import app.tessilla.files.LocalPrograms;
import app.tessilla.files.PartialFiles;
import app.tessilla.files.Places;
import app.tessilla.files.Scratch;
import app.tessilla.layout.PaneId;
import app.tessilla.plugin.StoreSessions;
import app.tessilla.plugin.api.FileConnection;
import app.tessilla.plugin.api.FileItem;
import app.tessilla.plugin.api.FileStore;
import app.tessilla.terminal.Appearance;
import app.tessilla.terminal.LocalTerminal;
import app.tessilla.testing.Fx;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

import static app.tessilla.testing.Fx.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A tab with the files of a store of a plugin: only the files, beside the local ones.
 */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class StoreTabTest {

  @TempDir
  Path directory;

  private final Themes themes = new Themes();
  private final MemoryStore store = new MemoryStore();
  private WorkspaceView view;
  private Stage stage;
  private Scratch scratch;

  @BeforeAll
  static void startToolkit() throws Exception {
    Fx.start();
  }

  @BeforeEach
  void open() throws Exception {
    store.files.put("/secchio/leggimi.txt", "ciao".getBytes(StandardCharsets.UTF_8));
    store.folders.add("/secchio/foto");
    scratch = new Scratch(directory.resolve("appunti"));
    var tools = new FileTools(new FakeFileDialogs(), PartialFiles.inMemory(), Places.inMemory(), scratch,
        new LocalPrograms("diff", directory.resolve("lp").toString(), directory.resolve("lpstat").toString()),
        _ -> {
        }, () -> {
        });
    run(() -> {
      view = new WorkspaceView((columns, rows, _) -> LocalTerminal.open(List.of("sh"), columns, rows),
          Appearance.defaults(), _ -> true, () -> {
      });
      view.setFileTools(tools);
      stage = new Stage();
      stage.setScene(themes.install(new Scene(view, 1200, 720)));
      stage.show();
    });
  }

  @AfterEach
  void close() throws Exception {
    run(() -> {
      view.close();
      stage.close();
    });
    scratch.close();
  }

  @Test
  void showsOnlyTheFiles() throws Exception {
    run(() -> view.openTab(StoreSessions.of(store)));
    PaneId pane = get(() -> view.workspace().selectedTab().orElseThrow().focused());
    var terminal = get(() -> view.frame(pane).terminal());
    await("the files are not shown", () -> {
      var table = terminal.lookup("#files-table");
      return table instanceof FileTable<?> files && files.files().size() == 2;
    });
    assertEquals("Secchio", get(() -> terminal.titleProperty().get()));
    run(() -> {
      // Beside the local files, and nothing to switch to.
      assertNotNull(terminal.lookup(".split-pane"));
      assertFalse(visible(terminal.lookup("#files-wide")));
      assertFalse(visible(terminal.lookup("#files-here")));
      terminal.toggleFiles(null);
      assertNotNull(terminal.lookup("#files-table"));
    });
    Fx.save(Fx.snapshot(view), "store-tab");

    run(() -> ((Button) terminal.lookup("#files-close")).fire());
    // The last tab is replaced by a new terminal.
    await("the tab did not close", () -> view.workspace().tabs().stream()
        .noneMatch(tab -> tab.root().panes().anyMatch(pane::equals)));
  }

  private static boolean visible(Node node) {
    return node != null && node.isVisible();
  }

  /**
   * Files in memory, in the folder {@code /secchio}.
   */
  private static final class MemoryStore implements FileStore {

    final Map<String, byte[]> files = Collections.synchronizedMap(new TreeMap<>());
    final Set<String> folders = Collections.synchronizedSet(new TreeSet<>(Set.of("/secchio")));

    @Override
    public String title() {
      return "Secchio";
    }

    @Override
    public FileConnection open() {
      return new FileConnection() {
        @Override
        public String home() {
          return "/secchio";
        }

        @Override
        public List<FileItem> list(String folder) {
          var items = new ArrayList<FileItem>();
          var prefix = folder.endsWith("/") ? folder : folder + "/";
          folders.stream().filter(path -> isChild(prefix, path))
              .forEach(path -> items.add(new FileItem(name(path), path, true, 0, Instant.EPOCH)));
          files.forEach((path, bytes) -> {
            if (isChild(prefix, path)) {
              items.add(new FileItem(name(path), path, false, bytes.length, Instant.EPOCH));
            }
          });
          return items;
        }

        private static boolean isChild(String prefix, String path) {
          return path.startsWith(prefix) && path.indexOf('/', prefix.length()) < 0 && path.length() > prefix.length();
        }

        private static String name(String path) {
          return path.substring(path.lastIndexOf('/') + 1);
        }

        @Override
        public Optional<FileItem> find(String path) {
          if (folders.contains(path)) {
            return Optional.of(new FileItem(name(path), path, true, 0, Instant.EPOCH));
          }
          return Optional.ofNullable(files.get(path))
              .map(bytes -> new FileItem(name(path), path, false, bytes.length, Instant.EPOCH));
        }

        @Override
        public void makeFolder(String path) {
          folders.add(path);
        }

        @Override
        public InputStream read(String path, long offset) throws IOException {
          var bytes = files.get(path);
          if (bytes == null) {
            throw new IOException("missing");
          }
          return new ByteArrayInputStream(bytes, (int) offset, bytes.length - (int) offset);
        }

        @Override
        public Upload write(String path, long size) {
          var buffer = new ByteArrayOutputStream();
          return new Upload() {
            @Override
            public void write(int b) {
              buffer.write(b);
            }

            @Override
            public void commit() {
              files.put(path, buffer.toByteArray());
            }
          };
        }

        @Override
        public void move(FileItem item, String target) {
          files.put(target, files.remove(item.path()));
        }

        @Override
        public void delete(FileItem item) {
          files.remove(item.path());
          folders.remove(item.path());
        }

        @Override
        public void close() {
        }
      };
    }
  }
}
