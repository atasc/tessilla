# Writing a plugin for Tessilla

A plugin adds commands, buttons beside the tabs, side panels, tabs that run a program, tabs with the
files of other services and pages of the settings. The panel of Claude is itself a plugin that comes
with Tessilla ([`plugins/assistant`](../plugins/assistant)), and so are the files of Amazon S3
([`plugins/s3`](../plugins/s3)); [`examples/hello`](../examples/hello) is a minimal one to start from.

> **A plugin has the same permissions as Tessilla.** It runs in the same process, without any
> sandbox: it can read the unlocked vault, the files of the user and every session. Tessilla says so
> before installing one; say so in your own documentation too.

> **A plugin is released under the GPL version 3.** It works through the API of Tessilla, in the
> same process, so it is a work based on Tessilla: like Tessilla, it can be conveyed only under the
> GNU General Public License version 3, with its source. See [NOTICE](../NOTICE).

## What a plugin is

A JAR with:

- a class that implements `app.tessilla.plugin.api.TessillaPlugin`, with a public constructor without
  parameters;
- the descriptor `META-INF/tessilla-plugin.properties`;
- optionally, its texts in `tessilla-plugin/<id>/messages_<language>.properties`, and any other
  resource it needs, such as stylesheets.

```properties
# META-INF/tessilla-plugin.properties
id=hello
name=Hello
version=1.0.0
api=1.0
class=com.example.hello.HelloPlugin
```

| Entry | Meaning |
|---|---|
| `id` | Lowercase letters, digits, `-` and `.`. It names the settings, the folders and the shortcuts of the plugin: **never change it** |
| `name` | What the user sees, in the list of plugins |
| `version` | The version of the plugin, as you like |
| `api` | The version of the API the plugin was compiled against, as `major.minor` |
| `class` | The class that implements `TessillaPlugin` |

Tessilla reads the descriptor before it loads any class, so a JAR that cannot run is refused with a
clear message instead of failing halfway.

## Building it

Compile against the JAR of the API, `tessilla-plugin-api-<version>.jar`. It is in every package of
Tessilla (in `/opt/tessilla/lib/app` on Debian and Ubuntu), or you can build it from the sources with
`./gradlew :plugin-api:jar` (it goes to `plugin-api/build/libs`).

```groovy
plugins {
    id 'java'
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(27)
    }
}

tasks.withType(JavaCompile).configureEach {
    options.release = 27
}

dependencies {
    compileOnly files('libs/tessilla-plugin-api-0.25.1.jar')
    // JavaFX comes with Tessilla.
    compileOnly 'org.openjfx:javafx-controls:27.0.1.1:linux'
}
```

Rules that Tessilla checks when it loads the plugin:

- **Java 27 or earlier, without `--enable-preview`.** Tessilla itself uses preview features, but
  classes compiled with them only run on the very same JDK, and would stop loading at the first update
  of the runtime in the package. Tessilla refuses them, and also classes compiled for a later Java.
- **The same major version of the API, and a minor one that is not newer.** A plugin compiled against
  1.0 runs with every 1.x; one compiled against 1.3 does not run with 1.2. A new major version means
  that the API changed in an incompatible way, and the plugins must be compiled again.

Use `compileOnly` for everything that Tessilla brings, and do not bundle it: the API, JavaFX, Jackson
(`tools.jackson.core`), Ikonli with the FontAwesome 6 pack, and SLF4J. Every plugin has its own class
loader, which asks the one of Tessilla first, so these libraries are shared and their versions are those
of Tessilla. Other libraries can go inside the JAR of the plugin (a "fat" JAR), in packages of their own.

## The plugin class

```java
public final class HelloPlugin implements TessillaPlugin {

    @Override
    public void start(PluginContext context) {
        var texts = context.texts();
        var toggle = context.commands().register("toggle", texts.tr("command.toggle"), "Ctrl+Alt+H",
                window -> window.setSidePanel(new Label(texts.tr("panel.greeting"))));
        context.toolbar().add(toggle, "☺");
    }
}
```

- `start` runs once, on the JavaFX thread, when Tessilla starts and before the windows open. Register
  everything there: later registrations are refused.
- If `start` throws, what it registered is taken away, the plugin is shown as failed in
  **Settings → Plugins**, and the others go on.
- `stop` runs when Tessilla quits, in the reverse order. What the plugin registered is taken away
  anyway; `stop` is for its own resources, such as processes or threads.
- Use JavaFX objects on the JavaFX thread only, as in any JavaFX application.

## What the context offers

| Method | What for |
|---|---|
| `plugin()` | The descriptor of the plugin, as `PluginInfo` |
| `texts()` | Texts in the language of Tessilla, see below |
| `store()` | Folders for settings, state and cache, and a way to write private files |
| `commands()` | Commands, with a default shortcut that the user can change in the settings |
| `toolbar()` | A button beside the tabs of every window, for a command |
| `sessions()` | Bringing back the tabs of the plugin after a restart |
| `settings()` | Pages of the settings window, after those of Tessilla |
| `windows()` | The main windows: side panel, tabs that run a program or show files, the title of the focused terminal |
| `dialogs()` | Questions and errors that look like those of Tessilla, and its theme for your own windows |
| `assistants()` | The MCP server of Tessilla, for plugins that start assistants |

Everything a method returns as `Registration` can be taken away earlier with `close()`.

### Commands and shortcuts

`commands().register(name, label, shortcut, action)` returns a command whose id is
`<plugin id>.<name>`. Tessilla saves the shortcut of the user under that id, so **never rename a
command**. If the default shortcut is already taken, by Tessilla or by another plugin, the command has
none until the user chooses one. The action receives the window where the user ran the command.

When a plugin is disabled, Tessilla keeps the shortcuts that the user chose for it in the settings file,
and gives them back when the plugin returns.

### Side panels and tabs

`AppWindow.setSidePanel(node)` shows a panel beside the tabs, in place of the one shown;
`setSidePanel(null)` hides it. A hidden panel is not closed: keep it, so that the user finds it as it
was, and release it in `AppWindow.onClose`.

`AppWindow.openTab(program)` opens a tab with a terminal that runs a `Program` on this computer.
`command()` is called on a background thread each time the terminal starts, so it may look for an
executable or ask the store for a file. If the program returns a `key()`, Tessilla saves the tab and,
after a restart, asks the supplier registered with `sessions().restore(key, …)` for the program again.
Start the key with the id of the plugin. While the plugin is disabled, its saved tabs keep their place
and say why they are empty.

### Files of other services

Since version 1.1 of the API, `AppWindow.openFiles(store)` opens a tab with the files of a `FileStore`,
such as the buckets of an object storage, beside the local files. Tessilla brings everything else, as
for the files of a host: the list, the transfers with their queue, pause and cancel, the editors, the
comparison of folders and the history of the operations. The plugin only reaches the service:

| `FileConnection` | What it does |
|---|---|
| `home()` | The folder shown first |
| `list(folder)`, `find(path)` | Files and folders, as `FileItem`; paths are absolute, with `/` |
| `makeFolder(path)` | Makes an empty folder |
| `read(path, offset)` | Reads a file from a position, which lets downloads continue after a pause |
| `write(path, size)` | Writes a file whole: it takes its place only with `Upload.commit()`, so a cancelled transfer leaves nothing behind |
| `move(item, target)`, `delete(item)` | Also for folders with their contents |
| `link(item, valid)` | Optional: a web address from which anyone can download a file until it expires. Tessilla offers it only if `FileStore.longestLink()` is not zero, and never asks for longer |

`FileStore.open()` is called on a background thread, once for the list and once for each transfer
running at the same time; closing a connection from another thread must make a waiting method fail,
because that is how Tessilla cancels. A message of an `IOException` is shown as it is. The files of a
store have no permissions, owners or symbolic links, and commands cannot run on them: Tessilla hides what needs
them. A store can still have its own window for who can use its files: if `FileStore.editsAccess()` is
true, **Permissions…** (F9) calls `editAccess(owner, items)` on the JavaFX thread, and the window opens
its own connections on other threads. If `FileStore.key()` is not empty, the tab is saved, and `sessions().restoreFiles(prefix, …)`
creates the store again from it after a restart.

### Settings and files

`store()` gives three folders named after the id of the plugin, created when first asked for:

| Folder | On Linux | For |
|---|---|---|
| `configFolder()` | `~/.config/tessilla/plugins/<id>` | Settings |
| `stateFolder()` | `~/.local/state/tessilla/plugins/<id>` | Data the user would miss, such as a history |
| `cacheFolder()` | `~/.cache/tessilla/plugins/<id>` | Files that can be deleted at any time |

`writePrivately(file, bytes)` replaces a file in one step, readable only by the user: use it for
anything that holds secrets or what the user typed. Removing a plugin leaves its folders.

`settings().add(title, supplier)` adds a page to the settings window. The supplier creates the page
each time the window opens; if the page is `AutoCloseable`, it is closed with the window.

### Texts

`texts().tr(key, values…)` reads `tessilla-plugin/<id>/messages_<language>.properties` from the JAR of
the plugin, in UTF-8, for the language chosen in Tessilla, and falls back to `messages_en.properties`.
`{0}`, `{1}` and so on are replaced by the values as they are; a missing key returns the key itself.

### Stylesheets

Load the resources of the plugin through its own classes, for example
`getClass().getResource("panel.css")`, so that they come from its JAR. The colors of the theme of
Tessilla are available as looked-up colors such as `-tessilla-surface`, `-tessilla-text` and
`-tessilla-border`; `dialogs().style(scene)` gives a window of the plugin the theme of Tessilla.

## Trying it

During development, point `TESSILLA_PLUGINS` at the JAR, at a folder of JARs, or at the folder of the
compiled classes (with the descriptor in `META-INF`); several paths are separated by `:` (`;` on
Windows):

```bash
TESSILLA_PLUGINS=build/libs/tessilla-hello-1.0.0.jar ./gradlew run
```

To install it for good, use **Settings → Plugins → Install from file…**: Tessilla checks the JAR, asks
for confirmation and copies it to `~/.local/share/tessilla/plugins/<id>.jar`. Every change in that page
takes effect at the next start. **Settings → Plugins** also shows why a plugin did not start.

If a plugin keeps Tessilla from starting, start it with `--safe-mode`: only the plugins that come with
Tessilla are loaded, and the others can be disabled or removed from the same page.

## What is not there yet

The API grows when a plugin needs it, because every method is a commitment. There is no way yet to add
tools to the MCP server, profiles of connections, or items to the menus; if your plugin needs one of
them, open an issue that describes what it would do.
