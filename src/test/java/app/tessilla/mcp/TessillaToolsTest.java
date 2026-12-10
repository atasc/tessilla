package app.tessilla.mcp;

import app.tessilla.profile.HostProfile;
import app.tessilla.profile.RouteResolver;
import app.tessilla.profile.SessionCatalog;
import app.tessilla.ssh.AuthMethod;
import app.tessilla.ssh.KnownHosts;
import app.tessilla.ssh.SshEnvironment;
import app.tessilla.terminal.LocalTerminal;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.terminal.UserPrompts;
import app.tessilla.testing.FakePrompts;
import app.tessilla.testing.Fx;
import app.tessilla.testing.TestServer;
import app.tessilla.vault.Vault;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ExitCallback;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class TessillaToolsTest {

    @TempDir
    Path directory;

    private Path root;
    private TestServer server;
    private TessillaTools tools;
    private McpProtocol protocol;
    private FakePrompts prompts;
    private boolean confirm = true;
    private final List<TerminalSession.Factory> tabs = new CopyOnWriteArrayList<>();
    private final List<HostProfile> hosts = new ArrayList<>();
    private int nextId;

    private final List<String> done = new ArrayList<>();
    private final FakeWindows windows = new FakeWindows();

    @BeforeEach
    void setUp() throws Exception {
        root = Files.createDirectory(directory.resolve("root"));
        server = new TestServer(TestServer.ecKey(), "segreta");
        server.serveFiles(root);
        server.server.setCommandFactory((_, command) -> new ShellCommand(command, root));
        server.start();
        hosts.add(new HostProfile(UUID.randomUUID(), "Server di prova", "Test", "127.0.0.1", server.port(), "anna",
                AuthMethod.PASSWORD, "", null, null));
        var environment = new SshEnvironment(new KnownHosts(directory.resolve("known_hosts"), List.of()),
                Optional.empty(), List.of());
        var sessions = new SessionCatalog(LocalTerminal::openShell, () -> List.copyOf(hosts),
                new RouteResolver(new Vault(directory.resolve("vault.json"))), environment);
        prompts = FakePrompts.answering("segreta");
        tools = new TessillaTools(new TessillaTools.Backend() {
            @Override
            public SessionCatalog sessions() {
                return sessions;
            }

            @Override
            public UserPrompts prompts() {
                return prompts;
            }

            @Override
            public boolean confirmConnections() {
                return confirm;
            }

            @Override
            public TerminalTools.Workspaces workspaces() {
                return windows;
            }
        });
        protocol = new McpProtocol(tools.allTools(), "1.0", TessillaTools.instructions());
    }

    /** Stands for the windows of Tessilla: it keeps what the tools asked for. */
    private final class FakeWindows implements TerminalTools.Workspaces {

        @Override
        public List<Tab> tabs() {
            return List.of(new Tab("1", 1, "", true,
                    List.of(new Pane("2", "1", 1, "andrea@dev", true, false, false))));
        }

        @Override
        public Pane openTab(TerminalSession.Factory factory) {
            TessillaToolsTest.this.tabs.add(factory);
            return new Pane("2", "1", 1, factory.title(), true, false, false);
        }

        @Override
        public Pane split(String pane, String side, TerminalSession.Factory factory) {
            TessillaToolsTest.this.tabs.add(factory);
            return new Pane("3", "1", 1, factory.title(), true, false, false);
        }

        @Override
        public void focus(String pane) {
            done.add("focus " + pane);
        }

        @Override
        public void closePane(String pane) {
            done.add("close pane " + pane);
        }

        @Override
        public void closeTab(String tab) {
            done.add("close tab " + tab);
        }

        @Override
        public void move(String pane, String where) {
            done.add("move " + pane + " to " + where);
        }

        @Override
        public void renameTab(String tab, String name) {
            done.add("rename " + tab + " as " + name);
        }

        @Override
        public String read(String pane, int lines) {
            done.add("read " + pane + " " + lines);
            return "andrea@dev:~$ ls\nfile.txt";
        }

        @Override
        public void write(String pane, String text, boolean enter) {
            done.add("write " + pane + " " + text + (enter ? " +enter" : ""));
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        tools.close();
        server.close();
        assertTrue(Fx.waitUntil(() -> Thread.getAllStackTraces().keySet().stream()
                .noneMatch(thread -> thread.getName().startsWith("ssh-close")), 10_000), "a connection did not close");
    }

    @Test
    void introducesItselfAndListsItsTools() {
        var answer = request("initialize", object().put("protocolVersion", "2025-03-26"));
        assertEquals("2025-03-26", answer.path("result").path("protocolVersion").asString());
        assertEquals("tessilla", answer.path("result").path("serverInfo").path("name").asString());
        assertTrue(answer.path("result").path("capabilities").has("tools"));

        var unknown = request("initialize", object().put("protocolVersion", "1999-01-01"));
        assertEquals(McpProtocol.VERSIONS.getFirst(), unknown.path("result").path("protocolVersion").asString());

        var names = new ArrayList<String>();
        request("tools/list", object()).path("result").path("tools").forEach(tool -> {
            names.add(tool.path("name").asString());
            assertEquals("object", tool.path("inputSchema").path("type").asString());
        });
        assertTrue(names.containsAll(List.of("list_hosts", "connect", "run_command", "shell_open", "read_file",
                "write_file", "edit_file", "upload", "download")), names.toString());

        // Notifications get no answer; unknown methods get an error.
        assertTrue(protocol.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").isEmpty());
        assertEquals(McpProtocol.METHOD_NOT_FOUND, request("nothing", object()).path("error").path("code").asInt());
        assertEquals(McpProtocol.PARSE_ERROR,
                protocol.handle("{not json").orElseThrow().path("error").path("code").asInt());
    }

    @Test
    void connectsToASavedHostAsTheTerminalsDoAndRunsCommands() throws Exception {
        var listed = call("list_hosts");
        assertTrue(listed.contains("Server di prova"), listed);
        assertTrue(listed.contains("anna@[127.0.0.1]:" + server.port()), listed);

        var connection = connect("server di prova");
        assertEquals("Connessione richiesta da Claude", prompts.titles().getFirst());
        assertTrue(prompts.titles().get(1).startsWith("Host sconosciuto"), prompts.titles().toString());
        assertEquals(List.of("segreta"), server.passwords);

        var output = call("run_command", "connection", connection, "command", "echo ciao; echo errore >&2; exit 3");
        assertTrue(output.contains("exit code: 3"), output);
        assertTrue(output.contains("--- stdout ---\nciao\n"), output);
        assertTrue(output.contains("--- stderr ---\nerrore\n"), output);

        Files.createDirectory(root.resolve("sotto"));
        var inFolder = call("run_command", "connection", connection, "command", "pwd", "cwd", root.resolve("sotto")
                .toString(), "stdin", "");
        assertTrue(inFolder.contains(root.resolve("sotto").toString()), inFolder);

        var fed = call("run_command", "connection", connection, "command", "tr a-z A-Z", "stdin", "parole");
        assertTrue(fed.contains("PAROLE"), fed);

        var slow = call("run_command", "connection", connection, "command", "sleep 30", "timeout_seconds", 1);
        assertTrue(slow.startsWith("The command was stopped after 1 seconds."), slow);

        // A second connection to the same host uses the same login.
        var again = connect("Server di prova");
        assertFalse(again.equals(connection));
        assertEquals(List.of("segreta"), server.passwords);
        assertTrue(call("list_hosts").contains(again));
        call("disconnect", "connection", again);
        assertTrue(fail("run_command", "connection", again, "command", "true").contains("There is no connection"));
    }

    @Test
    void stopsWhenTheUserDoesNotAllowTheConnection() throws Exception {
        prompts = new FakePrompts(_ -> Optional.empty());
        var refused = fail("connect", "host", "Server di prova");
        assertTrue(refused.contains("did not allow"), refused);
        assertEquals(List.of(), server.passwords);

        confirm = false;
        prompts = FakePrompts.answering("segreta");
        connect("anna@127.0.0.1:" + server.port());
        assertTrue(prompts.titles().getFirst().startsWith("Host sconosciuto"), prompts.titles().toString());
    }

    @Test
    void readsWritesAndEditsRemoteFiles() throws Exception {
        var connection = connect("Server di prova");
        assertTrue(call("write_file", "connection", connection, "path", "/note.txt", "content", "uno\ndue\ntre\n")
                .startsWith("Created /note.txt"));
        assertEquals("uno\ndue\ntre\n", Files.readString(root.resolve("note.txt")));
        // Nothing is replaced by accident, and nothing is left behind.
        assertTrue(fail("write_file", "connection", connection, "path", "/note.txt", "content", "x")
                .contains("already exists"));
        try (var files = Files.list(root)) {
            assertEquals(List.of("note.txt"), files.map(file -> file.getFileName().toString()).sorted().toList());
        }

        var read = call("read_file", "connection", connection, "path", "/note.txt", "offset", 2, "limit", 1,
                "line_numbers", true);
        assertEquals("lines 2-2; more lines follow (offset 3)\n     2\tdue\n", read);
        assertTrue(call("read_file", "connection", connection, "path", "note.txt").endsWith("uno\ndue\ntre\n"));

        Files.writeString(root.resolve("windows.txt"), "alfa\r\nbeta\r\nbeta\r\n");
        assertTrue(fail("edit_file", "connection", connection, "path", "/windows.txt", "old_text", "beta",
                "new_text", "gamma").contains("appears 2 times"));
        assertTrue(fail("edit_file", "connection", connection, "path", "/windows.txt", "old_text", "delta",
                "new_text", "gamma").contains("was not found"));
        call("edit_file", "connection", connection, "path", "/windows.txt", "old_text", "alfa\nbeta",
                "new_text", "alfa\nzeta");
        assertEquals("alfa\r\nzeta\r\nbeta\r\n", Files.readString(root.resolve("windows.txt")));
        call("edit_file", "connection", connection, "path", "/windows.txt", "old_text", "ta", "new_text", "TA",
                "replace_all", true);
        assertEquals("alfa\r\nzeTA\r\nbeTA\r\n", Files.readString(root.resolve("windows.txt")));

        call("write_file", "connection", connection, "path", "/note.txt", "content", "nuovo", "overwrite", true);
        assertEquals("nuovo", Files.readString(root.resolve("note.txt")));

        var bytes = new byte[] {0, 1, 2, (byte) 255};
        call("write_file", "connection", connection, "path", "/a/b/dati.bin", "encoding", "base64",
                "content", Base64.getEncoder().encodeToString(bytes), "make_folders", true);
        var encoded = call("read_file", "connection", connection, "path", "/a/b/dati.bin", "encoding", "base64");
        assertEquals("bytes 0-4 of 4\n" + Base64.getEncoder().encodeToString(bytes), encoded);
        assertTrue(fail("read_file", "connection", connection, "path", "/a/b/dati.bin").contains("not a text file"));

        var listing = call("list_files", "connection", connection, "path", "/");
        assertTrue(listing.contains("note.txt") && listing.contains("windows.txt"), listing);
        assertTrue(listing.lines().anyMatch(line -> line.startsWith("d") && line.endsWith("  a")), listing);
        assertTrue(call("file_info", "connection", connection, "path", "/note.txt").contains("size: 5 bytes"));
        assertTrue(call("file_info", "connection", connection, "path", "/nessuno").endsWith("does not exist"));

        call("move_file", "connection", connection, "source", "/note.txt", "target", "/a/nota.txt");
        assertEquals("nuovo", Files.readString(root.resolve("a/nota.txt")));
        assertTrue(fail("delete_file", "connection", connection, "path", "/a").contains("not empty"));
        call("delete_file", "connection", connection, "path", "/a", "recursive", true);
        assertFalse(Files.exists(root.resolve("a")));
        call("make_folder", "connection", connection, "path", "/x/y");
        assertTrue(Files.isDirectory(root.resolve("x/y")));
        assertTrue(fail("read_file", "connection", "local", "path", "/etc/hostname").contains("SSH connection"));
    }

    @Test
    void transfersFilesAndFolders() throws Exception {
        var connection = connect("Server di prova");
        var local = Files.createDirectories(directory.resolve("locale/progetto/src"));
        Files.writeString(local.resolve("main.c"), "int main() {}\n");
        Files.writeString(local.getParent().resolve("README"), "leggimi");
        var uploaded = call("upload", "connection", connection, "local_path", local.getParent().toString(),
                "remote_path", "/progetto");
        assertTrue(uploaded.startsWith("Uploaded 2 file(s)"), uploaded);
        assertEquals("leggimi", Files.readString(root.resolve("progetto/README")));
        assertEquals("int main() {}\n", Files.readString(root.resolve("progetto/src/main.c")));
        assertTrue(fail("upload", "connection", connection, "local_path", local.getParent().toString(),
                "remote_path", "/progetto").contains("already exists"));

        var copy = directory.resolve("copia");
        var downloaded = call("download", "connection", connection, "remote_path", "/progetto",
                "local_path", copy.toString());
        assertTrue(downloaded.startsWith("Downloaded 2 file(s)"), downloaded);
        assertEquals("int main() {}\n", Files.readString(copy.resolve("src/main.c")));
        Files.writeString(root.resolve("progetto/README"), "cambiato");
        assertTrue(fail("download", "connection", connection, "remote_path", "/progetto/README",
                "local_path", copy.resolve("README").toString()).contains("already exists"));
        call("download", "connection", connection, "remote_path", "/progetto/README",
                "local_path", copy.resolve("README").toString(), "overwrite", true);
        assertEquals("cambiato", Files.readString(copy.resolve("README")));
    }

    @Test
    void runsLocalCommandsAndInteractiveShells() throws Exception {
        var output = call("run_command", "connection", "local", "command", "echo $((6 * 7))", "cwd",
                directory.toString());
        assertTrue(output.contains("exit code: 0") && output.contains("42"), output);

        var opened = call("shell_open", "connection", "local");
        var shell = opened.lines().findFirst().orElseThrow().substring("shell: ".length());
        var answer = call("shell_send", "shell", shell, "text", "echo pronto-$((1 + 1))", "wait_ms", 5000);
        for (int i = 0; i < 10 && !answer.contains("pronto-2"); i++) {
            answer += call("shell_read", "shell", shell, "wait_ms", 1000);
        }
        assertTrue(answer.contains("pronto-2"), answer);
        assertFalse(answer.contains("\u001B"), "escape sequences are removed");
        call("shell_send", "shell", shell, "text", "exit");
        var end = "";
        for (int i = 0; i < 10 && !end.contains("[the shell has ended]"); i++) {
            end += call("shell_read", "shell", shell, "wait_ms", 1000);
        }
        assertTrue(end.contains("[the shell has ended]"), end);
        call("shell_close", "shell", shell);
        assertTrue(fail("shell_read", "shell", shell).contains("There is no shell"));
    }

    @Test
    void opensTerminalsForTheUser() throws Exception {
        assertTrue(call("open_terminal", "host", "Server di prova").contains("terminal 2"));
        call("open_terminal", "host", "local");
        assertEquals(List.of("Server di prova", ""), tabs.stream().map(TerminalSession.Factory::title).toList());
        assertTrue(fail("open_terminal", "host", "not a host!").contains("No saved host"));
    }

    @Test
    void takesTheBeginningOfTheNameOfASavedHost() throws Exception {
        // "Server" is not a machine to look up: it is the host that the user saved with a longer name.
        call("open_terminal", "host", "Server");
        assertEquals("Server di prova", tabs.getLast().title());
        hosts.add(new HostProfile(UUID.randomUUID(), "Server di scorta", "Test", "127.0.0.1", 22, "anna",
                AuthMethod.PASSWORD, "", null, null));
        var ambiguous = fail("open_terminal", "host", "Server");
        assertTrue(ambiguous.contains("Server di prova") && ambiguous.contains("Server di scorta"), ambiguous);
        // An address stays an address, even when a saved host starts with the same letters.
        call("open_terminal", "host", "anna@127.0.0.1:22");
        assertEquals("anna@127.0.0.1", tabs.getLast().title(), "the default port is not shown");
    }

    @Test
    void doesWithTabsAndTerminalsWhatTheUserDoes() throws Exception {
        var list = call("list_terminals");
        assertTrue(list.contains("tab 1") && list.contains("terminal 2  andrea@dev"), list);
        assertTrue(list.contains("[has the keyboard]"), list);

        assertTrue(call("split_terminal", "terminal", "2", "host", "local", "side", "below")
                .contains("terminal 3 below of 2"));
        assertEquals("", tabs.getLast().title(), "a local terminal beside the other one");
        assertTrue(call("read_terminal", "terminal", "2", "lines", 50).contains("file.txt"));
        call("write_terminal", "terminal", "2", "text", "ls -l");
        call("write_terminal", "terminal", "2", "text", "q", "enter", false);
        call("focus_terminal", "terminal", "2");
        call("move_terminal", "terminal", "2", "to", "new_window");
        call("rename_tab", "tab", "1", "name", "lavoro");
        call("close_terminal", "terminal", "3");
        call("close_tab", "tab", "1");
        assertEquals(List.of("read 2 50", "write 2 ls -l +enter", "write 2 q", "focus 2",
                "move 2 to new_window", "rename 1 as lavoro", "close pane 3", "close tab 1"), done);

        assertTrue(fail("split_terminal", "terminal", "2", "host", "local", "side", "sideways")
                .contains("side"));
    }

    @Test
    void refusesWrongArguments() {
        assertTrue(fail("connect").contains("Missing argument: host"));
        assertTrue(fail("connect", "host", "x", "other", 1).contains("Unknown argument: other"));
        assertTrue(fail("run_command", "connection", "local", "command", "true", "timeout_seconds", 0)
                .contains("between 1 and"));
        assertTrue(fail("read_file", "connection", 7, "path", "/").contains("must be a string"));
    }

    @Test
    void cleansTheOutputOfATerminal() {
        assertEquals("verde e normale\nfine", ShellBuffer.clean(
                "\u001B[32mverde\u001B[0m e normale\r\n\u001B]0;titolo\u0007fine"));
        assertEquals("100%", ShellBuffer.clean("10%\r50%\r100%"));
        assertEquals("ab", ShellBuffer.clean("abc\b"));
    }

    // --- Helpers ---

    private String connect(String host) {
        var text = call("connect", "host", host);
        return text.lines().filter(line -> line.startsWith("connection: ")).findFirst().orElseThrow()
                .substring("connection: ".length());
    }

    private String call(String tool, Object... arguments) {
        var result = callTool(tool, arguments);
        assertFalse(result.path("isError").asBoolean(), () -> result.toString());
        return result.path("content").get(0).path("text").asString();
    }

    private String fail(String tool, Object... arguments) {
        var result = callTool(tool, arguments);
        assertTrue(result.path("isError").asBoolean(), () -> result.toString());
        return result.path("content").get(0).path("text").asString();
    }

    private JsonNode callTool(String tool, Object... arguments) {
        var values = object();
        for (int i = 0; i < arguments.length; i += 2) {
            var name = (String) arguments[i];
            switch (arguments[i + 1]) {
                case String text -> values.put(name, text);
                case Integer number -> values.put(name, number);
                case Boolean flag -> values.put(name, flag);
                default -> throw new IllegalArgumentException();
            }
        }
        var params = object().put("name", tool);
        params.set("arguments", values);
        var answer = request("tools/call", params);
        assertFalse(answer.has("error"), () -> answer.toString());
        return answer.path("result");
    }

    private JsonNode request(String method, ObjectNode params) {
        var message = object().put("jsonrpc", "2.0").put("id", ++nextId).put("method", method);
        message.set("params", params);
        return protocol.handle(message).orElseThrow();
    }

    private static ObjectNode object() {
        return JsonNodeFactory.instance.objectNode();
    }

    /** Runs commands with the shell of this computer, in the folder that the server shows. */
    private static final class ShellCommand implements Command {

        private final String command;
        private final Path folder;
        private InputStream input;
        private OutputStream output;
        private OutputStream errors;
        private ExitCallback exit;
        private Process process;

        private ShellCommand(String command, Path folder) {
            this.command = command;
            this.folder = folder;
        }

        @Override
        public void setInputStream(InputStream in) {
            input = in;
        }

        @Override
        public void setOutputStream(OutputStream out) {
            output = out;
        }

        @Override
        public void setErrorStream(OutputStream err) {
            errors = err;
        }

        @Override
        public void setExitCallback(ExitCallback callback) {
            exit = callback;
        }

        @Override
        public void start(ChannelSession channel, Environment environment) throws IOException {
            process = new ProcessBuilder("/bin/sh", "-c", command).directory(folder.toFile()).start();
            Thread.ofVirtual().start(() -> copy(input, process.getOutputStream(), true));
            var out = Thread.ofVirtual().start(() -> copy(process.getInputStream(), output, false));
            var err = Thread.ofVirtual().start(() -> copy(process.getErrorStream(), errors, false));
            Thread.ofVirtual().start(() -> {
                try {
                    int status = process.waitFor();
                    out.join();
                    err.join();
                    exit.onExit(status);
                } catch (InterruptedException _) {
                    process.destroyForcibly();
                }
            });
        }

        private static void copy(InputStream from, OutputStream to, boolean close) {
            try {
                var buffer = new byte[8192];
                for (int read; (read = from.read(buffer)) >= 0; ) {
                    to.write(buffer, 0, read);
                    to.flush();
                }
            } catch (IOException _) {
                // One of the two ended.
            } finally {
                if (close) {
                    try {
                        to.close();
                    } catch (IOException _) {
                        // Nothing to do.
                    }
                }
            }
        }

        @Override
        public void destroy(ChannelSession channel) {
            if (process != null) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
    }
}
