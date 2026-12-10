package app.tessilla.mcp;

import app.tessilla.files.FilesException;
import app.tessilla.files.RemoteFile;
import app.tessilla.files.RemoteFiles;
import app.tessilla.files.RemoteText;
import app.tessilla.profile.HostProfile;
import app.tessilla.profile.SessionCatalog;
import app.tessilla.ssh.ConnectionSpec;
import app.tessilla.ssh.SshHost;
import app.tessilla.ssh.SshRoute;
import app.tessilla.ssh.SshSession;
import app.tessilla.ssh.SshSetup;
import app.tessilla.storage.UserDirectories;
import app.tessilla.terminal.LocalTerminal;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.terminal.UserPrompts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static app.tessilla.i18n.Texts.tr;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * What an assistant can do with Tessilla: connect to hosts, run commands, use interactive shells, and
 * read, write and transfer files. Connections are opened like those of the terminals, with the
 * credentials in the vault. Whatever needs the user, like a new host key or the master password, is
 * asked in Tessilla, never by the assistant.
 */
public final class TessillaTools implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(TessillaTools.class);

    /** The name of the connection to this computer, which is always available. */
    static final String LOCAL = "local";
    static final int MAX_OUTPUT_BYTES = 256 * 1024;
    static final int MAX_READ_CHARS = 256 * 1024;
    static final int MAX_LIST = 2000;
    private static final int DEFAULT_TIMEOUT = 120;
    private static final int MAX_TIMEOUT = 3600;
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    /** What the tools need from the application. */
    public interface Backend {

        SessionCatalog sessions();

        /** Where to ask the user, for connections without a terminal. */
        UserPrompts prompts();

        /** Whether the user must allow each new connection. */
        boolean confirmConnections();

        /** The tabs and the terminals of the user: the assistant opens, moves and reads them. */
        TerminalTools.Workspaces workspaces();
    }

    private record Connection(String id, String target, SshSession session) {
    }

    private record Shell(String id, String connection, ShellBuffer buffer) {
    }

    private final Backend backend;
    private final Map<String, Connection> connections = new LinkedHashMap<>();
    private final Map<String, Shell> shells = new LinkedHashMap<>();
    private final AtomicInteger counter = new AtomicInteger();

    public TessillaTools(Backend backend) {
        this.backend = backend;
    }

    /** Explains to the assistant how the tools fit together. */
    public static String instructions() {
        return """
                Tessilla is the user's terminal and SSH manager. Use these tools to work on the user's \
                saved SSH hosts and on this computer.
                Start with list_hosts, then connect to get a connection id. The connection "local" is \
                this computer and needs no connect. Use run_command for commands that end by themselves, \
                and shell_open/shell_send/shell_read for interactive programs (sudo prompts, REPLs, \
                top, editors). File tools work on SSH connections and use absolute paths or paths \
                relative to the remote home. Prefer edit_file for small changes to text files: it \
                fails instead of overwriting changes made by others. Passwords, host keys and the \
                master password are asked to the user inside Tessilla: if a call waits, the user may be \
                answering a prompt there. Disconnect when you are done.
                """ + TerminalTools.instructions();
    }

    public List<Tool> tools() {
        return List.of(
                Tool.named("list_hosts", "Lists the SSH hosts saved in Tessilla (name, group, address, "
                                + "jump host) and the connections that are open now. No secrets are shown.")
                        .reading(_ -> listHosts()),
                Tool.named("connect", "Opens a connection to a saved host, by its name or id, or to "
                                + "[user@]host[:port]. Uses the credentials saved in Tessilla's vault; the user "
                                + "may be asked in Tessilla to allow it, or to unlock the vault. Returns the "
                                + "connection id to use with the other tools.")
                        .text("host", "Name or id of a saved host, or [user@]host[:port]", true)
                        .changing(this::connect),
                Tool.named("disconnect", "Closes a connection and its interactive shells. Terminals "
                                + "opened by the user are not affected.")
                        .text("connection", "Connection id", true)
                        .changing(this::disconnect),
                Tool.named("run_command", "Runs a command and waits for it to end. On SSH connections it "
                                + "runs through the login shell of the remote user, without a terminal; on "
                                + "\"local\" it runs with /bin/sh on this computer. Returns standard output, "
                                + "standard error and the exit code. For programs that ask for input, use "
                                + "shell_open instead.")
                        .text("connection", "Connection id, or \"local\"", true)
                        .text("command", "The command line", true)
                        .text("cwd", "Folder to run it in", false)
                        .text("stdin", "Text to send to its standard input", false)
                        .number("timeout_seconds", "Longest time to wait, from 1 to " + MAX_TIMEOUT
                                + " (default " + DEFAULT_TIMEOUT + "). The command is stopped after it.")
                        .destructive(this::runCommand),
                Tool.named("shell_open", "Opens an interactive shell with a terminal, for programs that "
                                + "ask for input. Returns a shell id and what the shell wrote first.")
                        .text("connection", "Connection id, or \"local\"", true)
                        .number("columns", "Width of the terminal (default 200)")
                        .number("rows", "Height of the terminal (default 50)")
                        .destructive(this::shellOpen),
                Tool.named("shell_send", "Types text into an interactive shell, then returns what it wrote "
                                + "while waiting. Use key for special keys.")
                        .text("shell", "Shell id", true)
                        .text("text", "Text to type", false)
                        .flag("enter", "Whether to press Enter after the text (default true)")
                        .choice("key", "A special key to press after the text",
                                List.copyOf(KEYS.keySet()))
                        .number("wait_ms", "Longest time to wait for output, in milliseconds (default 2000)")
                        .flag("raw", "Keep the escape sequences of the terminal (default false)")
                        .destructive(this::shellSend),
                Tool.named("shell_read", "Returns what an interactive shell wrote since the last read, "
                                + "waiting for new output if there is none yet.")
                        .text("shell", "Shell id", true)
                        .number("wait_ms", "Longest time to wait for output, in milliseconds (default 2000)")
                        .flag("raw", "Keep the escape sequences of the terminal (default false)")
                        .reading(this::shellRead),
                Tool.named("shell_close", "Closes an interactive shell.")
                        .text("shell", "Shell id", true)
                        .changing(this::shellClose),
                Tool.named("list_files", "Lists a remote folder: type, permissions, owner, size, time of "
                                + "the last change and name.")
                        .text("connection", "Connection id", true)
                        .text("path", "Folder (default: the remote home)", false)
                        .reading(this::listFiles),
                Tool.named("file_info", "Describes a remote file or folder, or says that it does not exist.")
                        .text("connection", "Connection id", true)
                        .text("path", "Path of the file", true)
                        .reading(this::fileInfo),
                Tool.named("read_file", "Reads a remote file. Text is returned from a line, for a number "
                                + "of lines; with encoding \"base64\" the bytes are returned from an offset.")
                        .text("connection", "Connection id", true)
                        .text("path", "Path of the file", true)
                        .choice("encoding", "text (default) or base64", List.of("text", "base64"))
                        .number("offset", "First line (text, from 1) or first byte (base64, from 0)")
                        .number("limit", "Most lines (text, default 2000) or bytes (base64, default 1048576)")
                        .flag("line_numbers", "Prefix each line with its number (default false)")
                        .reading(this::readFile),
                Tool.named("write_file", "Writes a remote file in one step: it appears complete, or not at "
                                + "all. An existing file is replaced only with overwrite, and keeps its "
                                + "permissions.")
                        .text("connection", "Connection id", true)
                        .text("path", "Path of the file", true)
                        .text("content", "The new contents", true)
                        .choice("encoding", "text (default, UTF-8) or base64", List.of("text", "base64"))
                        .flag("overwrite", "Replace an existing file (default false)")
                        .flag("make_folders", "Make the missing folders of the path (default false)")
                        .destructive(this::writeFile),
                Tool.named("edit_file", "Replaces text in a remote UTF-8 text file, keeping its line endings. "
                                + "old_text must appear exactly once, unless replace_all is true. Fails, "
                                + "without changes, if someone else changes the file at the same time.")
                        .text("connection", "Connection id", true)
                        .text("path", "Path of the file", true)
                        .text("old_text", "The exact text to replace", true)
                        .text("new_text", "The text to put in its place", true)
                        .flag("replace_all", "Replace every occurrence (default false)")
                        .destructive(this::editFile),
                Tool.named("make_folder", "Makes a remote folder, and the missing ones above it.")
                        .text("connection", "Connection id", true)
                        .text("path", "Path of the folder", true)
                        .changing(this::makeFolder),
                Tool.named("move_file", "Moves or renames a remote file or folder. Never replaces anything.")
                        .text("connection", "Connection id", true)
                        .text("source", "Current path", true)
                        .text("target", "New path", true)
                        .changing(this::moveFile),
                Tool.named("delete_file", "Deletes a remote file, a link or an empty folder; with recursive, "
                                + "also a folder with its contents. Links are never followed.")
                        .text("connection", "Connection id", true)
                        .text("path", "Path of the file", true)
                        .flag("recursive", "Also delete a folder that is not empty (default false)")
                        .destructive(this::deleteFile),
                Tool.named("upload", "Copies a file or folder of this computer to the remote host. Each "
                                + "file appears complete, or not at all.")
                        .text("connection", "Connection id", true)
                        .text("local_path", "File or folder on this computer", true)
                        .text("remote_path", "Destination path on the host", true)
                        .flag("overwrite", "Replace existing files (default false)")
                        .destructive(this::upload),
                Tool.named("download", "Copies a remote file or folder to this computer. Each file appears "
                                + "complete, or not at all.")
                        .text("connection", "Connection id", true)
                        .text("remote_path", "File or folder on the host", true)
                        .text("local_path", "Destination path on this computer", true)
                        .flag("overwrite", "Replace existing files (default false)")
                        .destructive(this::download));
    }

    /** These tools, and the ones about the tabs and the terminals of the user. */
    public List<Tool> allTools() {
        var all = new ArrayList<Tool>(tools());
        all.addAll(new TerminalTools(backend.workspaces(), this::factoryFor).tools());
        return all;
    }

    /** The session to open for a host, by name, by id, by address, or this computer. */
    private TerminalSession.Factory factoryFor(String host) throws IOException, ToolException {
        if (host.strip().equals(LOCAL)) {
            return backend.sessions().local();
        }
        return switch (find(host)) {
            case Saved(var profile) -> backend.sessions().saved(profile);
            case Address(var address) -> backend.sessions().quick(address);
        };
    }

    // --- Hosts and connections ---

    private String listHosts() throws IOException {
        var hosts = backend.sessions().hosts();
        var names = hosts.stream().collect(Collectors.toMap(HostProfile::id, HostProfile::name));
        var text = new StringBuilder();
        if (hosts.isEmpty()) {
            text.append("No saved hosts.\n");
        } else {
            text.append("Saved hosts:\n");
            hosts.stream().sorted(Comparator.comparing(HostProfile::group).thenComparing(HostProfile::name))
                    .forEach(host -> {
                        text.append("- ").append(host.name());
                        if (!host.group().isEmpty()) {
                            text.append("  [group: ").append(host.group()).append(']');
                        }
                        text.append("  ").append(host.label());
                        if (host.jump() != null) {
                            text.append("  via ").append(names.getOrDefault(host.jump(), "?"));
                        }
                        text.append("  id=").append(host.id()).append('\n');
                    });
        }
        text.append("\nOpen connections:\n- local  (this computer)\n");
        synchronized (this) {
            connections.values().forEach(connection -> text.append("- ").append(connection.id()).append("  ")
                    .append(connection.target()).append(connection.session().isOpen() ? "" : "  (closed)")
                    .append('\n'));
            shells.values().forEach(shell -> text.append("  shell ").append(shell.id()).append(" on ")
                    .append(shell.connection()).append(shell.buffer().ended() ? " (ended)" : "").append('\n'));
        }
        return text.toString();
    }

    /** A saved host, or an address. */
    private sealed interface Target {
    }

    private record Saved(HostProfile profile) implements Target {
    }

    private record Address(SshHost host) implements Target {
    }

    private Target find(String text) throws IOException, ToolException {
        var wanted = text.strip();
        var hosts = backend.sessions().hosts();
        try {
            var id = UUID.fromString(wanted);
            var found = hosts.stream().filter(host -> host.id().equals(id)).findFirst();
            if (found.isPresent()) {
                return new Saved(found.get());
            }
        } catch (IllegalArgumentException _) {
            // Not an id.
        }
        var named = hosts.stream().filter(host -> host.name().equalsIgnoreCase(wanted)).toList();
        if (named.size() == 1) {
            return new Saved(named.getFirst());
        }
        if (named.size() > 1) {
            throw new ToolException("More saved hosts are named " + wanted + ": use one of their ids: "
                    + named.stream().map(host -> host.id() + " (" + host.label() + ")")
                    .collect(Collectors.joining(", ")));
        }
        // A short name like "dev-6" is a saved host called "dev-6.example.net" much more often than
        // a machine to look up in the DNS: an address of its own has a user, a port or a dot.
        if (!wanted.contains("@") && !wanted.contains(":")) {
            var starting = hosts.stream()
                    .filter(host -> host.name().toLowerCase(Locale.ROOT)
                            .startsWith(wanted.toLowerCase(Locale.ROOT)))
                    .toList();
            if (starting.size() == 1) {
                return new Saved(starting.getFirst());
            }
            if (starting.size() > 1) {
                throw new ToolException("The name " + wanted + " is the beginning of more saved hosts: "
                        + starting.stream().map(HostProfile::name).collect(Collectors.joining(", "))
                        + ". Use the whole name, or its id.");
            }
        }
        try {
            return new Address(SshHost.parse(wanted, System.getProperty("user.name")));
        } catch (IllegalArgumentException e) {
            throw new ToolException("No saved host is named " + wanted + ", and it is not an address: "
                    + e.getMessage());
        }
    }

    private String connect(McpProtocol.Arguments arguments) throws Exception {
        var target = find(arguments.text("host"));
        var label = switch (target) {
            case Saved(var profile) -> profile.name() + " (" + profile.label() + ")";
            case Address(var host) -> host.label();
        };
        var prompts = backend.prompts();
        // The panel of Tessilla asked already, in the conversation.
        if (backend.confirmConnections() && !McpHttpServer.fromPanel()) {
            askPermission(prompts, tr("mcp.connectTitle"), tr("mcp.connectMessage", label), tr("mcp.allow"));
        }
        SshSetup setup = switch (target) {
            case Saved(var profile) -> backend.sessions().setup(profile.id(), prompts);
            case Address(var host) -> SshSetup.of(ConnectionSpec.shared(SshRoute.direct(host)));
        };
        var session = SshSession.open(setup, backend.sessions().environment(), prompts);
        var id = "c" + counter.incrementAndGet();
        synchronized (this) {
            connections.put(id, new Connection(id, label, session));
        }
        LOG.info("MCP connection {} to {}", id, session.label());
        String home;
        try (var files = session.files().open()) {
            home = files.home();
        } catch (IOException e) {
            home = "unknown (" + e.getMessage() + ")";
        }
        return "Connected to " + label + ".\nconnection: " + id + "\nremote home: " + home;
    }

    /** Asks the user, and fails if they refuse. */
    private static void askPermission(UserPrompts prompts, String title, String message, String accept)
            throws ToolException, InterruptedException {
        var answer = prompts.ask(new UserPrompts.Prompt(title, message, List.of(), accept));
        try {
            if (answer.get().isEmpty()) {
                throw new ToolException("The user did not allow it in Tessilla");
            }
        } catch (InterruptedException e) {
            answer.cancel(false);
            throw e;
        } catch (ExecutionException | java.util.concurrent.CancellationException e) {
            throw new ToolException("The user did not allow it in Tessilla");
        }
    }

    private String disconnect(McpProtocol.Arguments arguments) throws ToolException {
        var id = arguments.text("connection");
        Connection connection;
        List<Shell> closing;
        synchronized (this) {
            connection = connections.remove(id);
            if (connection == null && !id.equals(LOCAL)) {
                throw new ToolException("There is no connection " + id);
            }
            closing = shells.values().stream().filter(shell -> shell.connection().equals(id)).toList();
            closing.forEach(shell -> shells.remove(shell.id()));
        }
        closing.forEach(shell -> shell.buffer().close());
        if (connection != null) {
            connection.session().close();
        }
        return "Closed " + id + (closing.isEmpty() ? "" : " and " + closing.size() + " shell(s)") + ".";
    }

    private synchronized SshSession session(String id) throws ToolException {
        if (id.equals(LOCAL)) {
            throw new ToolException("File tools need an SSH connection. For this computer, use your own "
                    + "file tools, or run_command on \"local\".");
        }
        var connection = connections.get(id);
        if (connection == null) {
            throw new ToolException("There is no connection " + id + ": use connect first");
        }
        if (!connection.session().isOpen()) {
            throw new ToolException("The connection " + id + " was lost: disconnect it and connect again");
        }
        return connection.session();
    }

    // --- Commands ---

    private String runCommand(McpProtocol.Arguments arguments) throws Exception {
        var id = arguments.text("connection");
        var command = arguments.text("command");
        var cwd = arguments.text("cwd", "");
        var stdin = arguments.text("stdin", "");
        var timeout = Duration.ofSeconds(arguments.number("timeout_seconds", DEFAULT_TIMEOUT, 1, MAX_TIMEOUT));
        SshSession.Result result;
        if (id.equals(LOCAL)) {
            result = runLocally(command, cwd, stdin, timeout);
        } else {
            var line = cwd.isEmpty() ? command : "cd -- " + quote(cwd) + " && " + command;
            result = session(id).run(line, stdin, timeout, MAX_OUTPUT_BYTES);
        }
        var text = new StringBuilder();
        if (result.timedOut()) {
            text.append("The command was stopped after ").append(timeout.toSeconds()).append(" seconds.\n");
        }
        text.append("exit code: ").append(result.status().isPresent()
                ? String.valueOf(result.status().getAsInt()) : "unknown").append('\n');
        if (result.truncated()) {
            text.append("(output truncated to ").append(MAX_OUTPUT_BYTES / 1024).append(" KiB)\n");
        }
        text.append("--- stdout ---\n").append(result.output());
        if (!result.errors().isEmpty()) {
            text.append(result.output().endsWith("\n") || result.output().isEmpty() ? "" : "\n")
                    .append("--- stderr ---\n").append(result.errors());
        }
        return text.toString();
    }

    private static SshSession.Result runLocally(String command, String cwd, String stdin, Duration timeout)
            throws IOException, InterruptedException {
        var builder = new ProcessBuilder("/bin/sh", "-c", command);
        builder.directory(cwd.isEmpty() ? UserDirectories.home().toFile() : Path.of(expand(cwd)).toFile());
        var process = builder.start();
        var output = new ByteArrayOutputStream();
        var errors = new ByteArrayOutputStream();
        var truncated = new boolean[2];
        var readers = List.of(
                Thread.ofVirtual().start(() -> truncated[0] = collect(process.getInputStream(), output)),
                Thread.ofVirtual().start(() -> truncated[1] = collect(process.getErrorStream(), errors)));
        try (var input = process.getOutputStream()) {
            input.write(stdin.getBytes(UTF_8));
        } catch (IOException _) {
            // The command does not read its input.
        }
        boolean ended;
        try {
            ended = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
        for (var reader : readers) {
            reader.join(Duration.ofSeconds(5));
        }
        synchronized (output) {
            synchronized (errors) {
                return new SshSession.Result(output.toString(UTF_8), errors.toString(UTF_8),
                        ended ? java.util.OptionalInt.of(process.exitValue()) : java.util.OptionalInt.empty(),
                        !ended, truncated[0] || truncated[1]);
            }
        }
    }

    /** Reads everything, keeping only the first part. Returns whether something was left out. */
    private static boolean collect(InputStream input, ByteArrayOutputStream target) {
        boolean truncated = false;
        var buffer = new byte[8192];
        try (input) {
            for (int read; (read = input.read(buffer)) >= 0; ) {
                synchronized (target) {
                    int room = Math.max(0, MAX_OUTPUT_BYTES - target.size());
                    truncated |= read > room;
                    target.write(buffer, 0, Math.min(read, room));
                }
            }
        } catch (IOException _) {
            // The process ended.
        }
        return truncated;
    }

    /** Quotes a word for a POSIX shell. */
    static String quote(String text) {
        return "'" + text.replace("'", "'\\''") + "'";
    }

    // --- Interactive shells ---

    /** Special keys, as a terminal sends them. */
    private static final Map<String, String> KEYS = keys();

    private static Map<String, String> keys() {
        var keys = new LinkedHashMap<String, String>();
        keys.put("enter", "\r");
        keys.put("tab", "\t");
        keys.put("escape", "\u001B");
        keys.put("backspace", "\u007F");
        keys.put("up", "\u001B[A");
        keys.put("down", "\u001B[B");
        keys.put("right", "\u001B[C");
        keys.put("left", "\u001B[D");
        keys.put("ctrl-c", "\u0003");
        keys.put("ctrl-d", "\u0004");
        keys.put("ctrl-z", "\u001A");
        keys.put("ctrl-l", "\u000C");
        keys.put("ctrl-r", "\u0012");
        return keys;
    }

    private String shellOpen(McpProtocol.Arguments arguments) throws Exception {
        var id = arguments.text("connection");
        int columns = arguments.number("columns", 200, 20, 1000);
        int rows = arguments.number("rows", 50, 5, 500);
        ShellBuffer buffer;
        if (id.equals(LOCAL)) {
            var terminal = LocalTerminal.openShell(columns, rows);
            buffer = new ShellBuffer(terminal.output(), terminal.input(), terminal, () -> terminal.exitCode().isEmpty());
        } else {
            var shell = session(id).openShell(columns, rows);
            buffer = new ShellBuffer(shell.output(), shell.input(), shell, shell::isOpen);
        }
        var shellId = "s" + counter.incrementAndGet();
        synchronized (this) {
            shells.put(shellId, new Shell(shellId, id, buffer));
        }
        return "shell: " + shellId + "\n" + buffer.read(Duration.ofMillis(1500), false);
    }

    private synchronized Shell shell(String id) throws ToolException {
        var shell = shells.get(id);
        if (shell == null) {
            throw new ToolException("There is no shell " + id);
        }
        return shell;
    }

    private String shellSend(McpProtocol.Arguments arguments) throws Exception {
        var shell = shell(arguments.text("shell"));
        var text = arguments.text("text", "");
        var key = arguments.text("key", "");
        boolean enter = arguments.flag("enter", key.isEmpty());
        if (!key.isEmpty() && !KEYS.containsKey(key)) {
            throw new ToolException("Unknown key " + key);
        }
        if (shell.buffer().ended()) {
            throw new ToolException("The shell has ended: close it and open another one");
        }
        var typed = text + (key.isEmpty() ? "" : KEYS.get(key)) + (enter ? "\r" : "");
        if (typed.isEmpty()) {
            throw new ToolException("Nothing to send: give text, key or enter");
        }
        shell.buffer().send(typed);
        return shell.buffer().read(Duration.ofMillis(arguments.number("wait_ms", 2000, 0, 600_000)),
                arguments.flag("raw", false));
    }

    private String shellRead(McpProtocol.Arguments arguments) throws Exception {
        var shell = shell(arguments.text("shell"));
        return shell.buffer().read(Duration.ofMillis(arguments.number("wait_ms", 2000, 0, 600_000)),
                arguments.flag("raw", false));
    }

    private String shellClose(McpProtocol.Arguments arguments) throws ToolException {
        var id = arguments.text("shell");
        Shell shell;
        synchronized (this) {
            shell = shells.remove(id);
        }
        if (shell == null) {
            throw new ToolException("There is no shell " + id);
        }
        shell.buffer().close();
        return "Closed " + id + ".";
    }

    // --- Remote files ---

    /** Uses a channel of its own, so that tools can run at the same time. */
    @FunctionalInterface
    private interface FileWork<T> {
        T run(RemoteFiles files) throws Exception;
    }

    private <T> T withFiles(McpProtocol.Arguments arguments, FileWork<T> work) throws Exception {
        try (var files = session(arguments.text("connection")).files().open()) {
            return work.run(files);
        }
    }

    /** Makes a path absolute: a relative one starts from the remote home. */
    private static String absolute(RemoteFiles files, String path) throws IOException, ToolException {
        var text = path.strip();
        if (text.isEmpty()) {
            throw new ToolException("The path is empty");
        }
        if (text.indexOf('\0') >= 0) {
            throw new ToolException("The path contains a null character");
        }
        if (text.equals("~")) {
            return files.home();
        }
        if (text.startsWith("~/")) {
            text = text.substring(2);
        }
        var path0 = text.startsWith("/") ? text : RemoteFiles.join(files.home(), text);
        // The file operations expect no trailing slash, except for the root.
        while (path0.length() > 1 && path0.endsWith("/")) {
            path0 = path0.substring(0, path0.length() - 1);
        }
        return path0;
    }

    private static RemoteFile existing(RemoteFiles files, String path) throws IOException, ToolException {
        return files.find(path).orElseThrow(() -> new ToolException(path + " does not exist"));
    }

    private String listFiles(McpProtocol.Arguments arguments) throws Exception {
        return withFiles(arguments, files -> {
            var folder = arguments.has("path") ? absolute(files, arguments.text("path")) : files.home();
            var entries = new ArrayList<>(files.list(folder));
            entries.sort(Comparator.comparing((RemoteFile file) -> !file.folder()).thenComparing(RemoteFile::name));
            var text = new StringBuilder(folder).append(" (").append(entries.size()).append(" entries)\n");
            entries.stream().limit(MAX_LIST).forEach(file -> text.append(describe(file)).append('\n'));
            if (entries.size() > MAX_LIST) {
                text.append("... ").append(entries.size() - MAX_LIST).append(" more entries not shown\n");
            }
            return text.toString();
        });
    }

    private static String describe(RemoteFile file) {
        char type = file.link() ? 'l' : file.folder() ? 'd' : file.regular() ? '-' : '?';
        return type + permissions(file.permissions()) + "  " + (file.owner().isEmpty() ? "-" : file.owner())
                + "  " + file.size() + "  " + TIME.format(file.modified()) + "  "
                + RemoteFile.visible(file.name()) + (file.link() && file.folder() ? "/" : "");
    }

    private static String permissions(int bits) {
        var text = new StringBuilder();
        var letters = "rwxrwxrwx";
        for (int i = 0; i < 9; i++) {
            text.append((bits & (1 << (8 - i))) != 0 ? letters.charAt(i) : '-');
        }
        return text.toString();
    }

    private String fileInfo(McpProtocol.Arguments arguments) throws Exception {
        return withFiles(arguments, files -> {
            var path = absolute(files, arguments.text("path"));
            var found = files.find(path);
            if (found.isEmpty()) {
                return path + " does not exist";
            }
            var file = found.get();
            var text = new StringBuilder("path: ").append(path).append('\n');
            text.append("type: ").append(file.link() ? "symbolic link to a " : "")
                    .append(file.folder() ? "folder" : file.regular() ? "file" : "special file").append('\n');
            if (file.link()) {
                try {
                    text.append("target: ").append(files.resolve(path)).append('\n');
                } catch (IOException e) {
                    text.append("target: not reachable (").append(e.getMessage()).append(")\n");
                }
            }
            text.append("size: ").append(file.size()).append(" bytes\n");
            text.append("permissions: ").append(permissions(file.permissions()))
                    .append(String.format(Locale.ROOT, " (%04o)", file.permissions())).append('\n');
            text.append("owner: ").append(file.owner().isEmpty() ? "unknown" : file.owner()).append('\n');
            text.append("modified: ").append(TIME.format(file.modified())).append('\n');
            return text.toString();
        });
    }

    private String readFile(McpProtocol.Arguments arguments) throws Exception {
        boolean binary = arguments.text("encoding", "text").equals("base64");
        return withFiles(arguments, files -> {
            var path = absolute(files, arguments.text("path"));
            var file = existing(files, path);
            if (!file.regular()) {
                throw new ToolException(path + " is not a regular file");
            }
            return binary ? readBytes(files, path, file, arguments) : readText(files, path, arguments);
        });
    }

    private static String readBytes(RemoteFiles files, String path, RemoteFile file, McpProtocol.Arguments arguments)
            throws Exception {
        int offset = arguments.number("offset", 0, 0, Integer.MAX_VALUE);
        int limit = arguments.number("limit", 1024 * 1024, 1, 8 * 1024 * 1024);
        byte[] bytes;
        try (var input = files.read(path, offset)) {
            bytes = input.readNBytes(limit);
        }
        return "bytes " + offset + "-" + (offset + bytes.length) + " of " + file.size() + "\n"
                + Base64.getEncoder().encodeToString(bytes);
    }

    private static String readText(RemoteFiles files, String path, McpProtocol.Arguments arguments) throws Exception {
        int first = arguments.number("offset", 1, 1, Integer.MAX_VALUE);
        int limit = arguments.number("limit", 2000, 1, 100_000);
        boolean numbers = arguments.flag("line_numbers", false);
        var decoder = UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        var text = new StringBuilder();
        int line = 0;
        int shown = 0;
        boolean more = false;
        boolean cut = false;
        try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(files.read(path), decoder))) {
            for (String current; (current = reader.readLine()) != null; ) {
                line++;
                if (line == 1 && current.indexOf('\0') >= 0) {
                    throw new ToolException(path + " is not a text file: read it with encoding base64");
                }
                if (line < first) {
                    continue;
                }
                if (shown == limit || text.length() + current.length() > MAX_READ_CHARS) {
                    more = true;
                    cut = shown < limit;
                    break;
                }
                if (numbers) {
                    text.append(String.format(Locale.ROOT, "%6d\t", line));
                }
                text.append(current).append('\n');
                shown++;
            }
            // Some protocols can only use the channel again after the end was read.
            if (more) {
                while (reader.read() >= 0) {
                    // Only reaching the end matters.
                }
            }
        }
        if (shown == 0) {
            return line == 0 ? "(the file is empty)" : "(the file has only " + line + " lines)";
        }
        var header = "lines " + first + "-" + (first + shown - 1)
                + (more ? (cut ? " (stopped at " + MAX_READ_CHARS / 1024 + " KiB; continue with offset "
                + (first + shown) + ")" : "; more lines follow (offset " + (first + shown) + ")")
                : " (end of file)");
        return header + "\n" + text;
    }

    private String writeFile(McpProtocol.Arguments arguments) throws Exception {
        var content = arguments.text("content");
        byte[] bytes;
        if (arguments.text("encoding", "text").equals("base64")) {
            try {
                bytes = Base64.getDecoder().decode(content.strip());
            } catch (IllegalArgumentException e) {
                throw new ToolException("The content is not valid base64");
            }
        } else {
            bytes = content.getBytes(UTF_8);
        }
        boolean overwrite = arguments.flag("overwrite", false);
        boolean makeFolders = arguments.flag("make_folders", false);
        return withFiles(arguments, files -> {
            var path = absolute(files, arguments.text("path"));
            if (makeFolders) {
                makeFolders(files, RemoteFiles.parentOf(path));
            }
            var replaced = put(files, path, bytes, overwrite, 0644, Optional.empty());
            return (replaced ? "Replaced " : "Created ") + path + " (" + bytes.length + " bytes).";
        });
    }

    /**
     * Writes a temporary file next to the target, then moves it into place.
     *
     * @param permissions for a new file; an existing one keeps its own
     * @return whether a file was replaced
     */
    private static boolean put(RemoteFiles files, String path, byte[] bytes, boolean overwrite, int permissions,
                               Optional<Instant> modified) throws IOException, ToolException {
        return put(files, path, new java.io.ByteArrayInputStream(bytes), bytes.length, overwrite, permissions,
                modified);
    }

    private static boolean put(RemoteFiles files, String path, InputStream source, long size, boolean overwrite,
                               int permissions, Optional<Instant> modified) throws IOException, ToolException {
        var found = files.find(path);
        if (found.isPresent()) {
            if (!overwrite) {
                throw new ToolException(path + " already exists: set overwrite to replace it");
            }
            if (found.get().folder() || !found.get().regular()) {
                throw new ToolException(path + " exists and is not a regular file");
            }
            if (found.get().link()) {
                throw new ToolException(path + " is a symbolic link: write to its target instead");
            }
            if (!files.canReplace()) {
                throw new ToolException("This server cannot replace a file in one step");
            }
        }
        var temporary = RemoteFiles.join(RemoteFiles.parentOf(path), ".tessilla-" + UUID.randomUUID() + ".part");
        try {
            try (var output = files.create(temporary, size)) {
                source.transferTo(output);
            }
            files.setPermissions(temporary, found.map(RemoteFile::permissions).orElse(permissions));
            if (modified.isPresent()) {
                files.setModified(temporary, modified.get());
            }
            if (found.isPresent()) {
                files.publishOver(temporary, path);
            } else {
                files.publish(temporary, path);
            }
        } catch (IOException | RuntimeException e) {
            try {
                if (files.find(temporary).isPresent()) {
                    files.remove(temporary);
                }
            } catch (IOException | RuntimeException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
        return found.isPresent();
    }

    private static void makeFolders(RemoteFiles files, String folder) throws IOException, ToolException {
        var missing = new ArrayList<String>();
        var current = folder;
        // The root always exists, and has no name to describe it.
        while (!current.equals("/")) {
            var found = files.find(current);
            if (found.isPresent()) {
                if (!found.get().folder()) {
                    throw new ToolException(current + " exists and is not a folder");
                }
                break;
            }
            missing.addFirst(current);
            current = RemoteFiles.parentOf(current);
        }
        for (var path : missing) {
            files.makeFolder(path);
        }
    }

    private String editFile(McpProtocol.Arguments arguments) throws Exception {
        var oldText = arguments.text("old_text");
        var newText = arguments.text("new_text");
        boolean all = arguments.flag("replace_all", false);
        if (oldText.isEmpty()) {
            throw new ToolException("old_text is empty: use write_file to write a whole file");
        }
        if (oldText.equals(newText)) {
            throw new ToolException("old_text and new_text are the same");
        }
        return withFiles(arguments, files -> {
            var path = absolute(files, arguments.text("path"));
            var file = existing(files, path);
            RemoteText loaded;
            try {
                loaded = RemoteText.load(files, file);
            } catch (FilesException e) {
                throw new ToolException(e.getMessage(), e);
            }
            var text = loaded.text();
            // Line endings are \n in the loaded text, whatever the file uses.
            var wanted = oldText.replace("\r\n", "\n");
            var replacement = newText.replace("\r\n", "\n");
            int count = occurrences(text, wanted);
            if (count == 0) {
                throw new ToolException("old_text was not found in " + path
                        + ". Read the file again: spaces, tabs and line breaks must match exactly.");
            }
            if (count > 1 && !all) {
                throw new ToolException("old_text appears " + count + " times in " + path
                        + ": add more of the surrounding text to make it unique, or set replace_all");
            }
            var changed = all ? text.replace(wanted, replacement) : replaceFirst(text, wanted, replacement);
            var saved = loaded.save(files, changed, false);
            if (saved.isEmpty()) {
                throw new ToolException(path + " was changed by someone else while editing it: nothing was "
                        + "saved. Read it again and retry.");
            }
            return "Edited " + loaded.path() + ": " + (all ? count : 1) + " replacement(s).";
        });
    }

    private static int occurrences(String text, String wanted) {
        int count = 0;
        for (int at = text.indexOf(wanted); at >= 0; at = text.indexOf(wanted, at + wanted.length())) {
            count++;
        }
        return count;
    }

    private static String replaceFirst(String text, String wanted, String replacement) {
        int at = text.indexOf(wanted);
        return text.substring(0, at) + replacement + text.substring(at + wanted.length());
    }

    private String makeFolder(McpProtocol.Arguments arguments) throws Exception {
        return withFiles(arguments, files -> {
            var path = absolute(files, arguments.text("path"));
            var found = files.find(path);
            if (found.isPresent()) {
                if (!found.get().folder()) {
                    throw new ToolException(path + " exists and is not a folder");
                }
                return path + " already exists.";
            }
            makeFolders(files, path);
            return "Made " + path + ".";
        });
    }

    private String moveFile(McpProtocol.Arguments arguments) throws Exception {
        return withFiles(arguments, files -> {
            var source = absolute(files, arguments.text("source"));
            var target = absolute(files, arguments.text("target"));
            var file = existing(files, source);
            if (files.find(target).isPresent()) {
                throw new ToolException(target + " already exists");
            }
            files.move(file, target);
            return "Moved " + source + " to " + target + ".";
        });
    }

    private String deleteFile(McpProtocol.Arguments arguments) throws Exception {
        boolean recursive = arguments.flag("recursive", false);
        return withFiles(arguments, files -> {
            var path = absolute(files, arguments.text("path"));
            if (path.equals("/") || path.equals(files.home())) {
                throw new ToolException("Deleting " + path + " is not allowed");
            }
            var file = existing(files, path);
            if (file.folder() && !file.link() && !recursive) {
                if (!files.list(path).isEmpty()) {
                    throw new ToolException(path + " is a folder that is not empty: set recursive to delete it "
                            + "with its contents");
                }
                files.removeFolder(path);
            } else {
                files.delete(file);
            }
            return "Deleted " + path + ".";
        });
    }

    // --- Transfers ---

    private String upload(McpProtocol.Arguments arguments) throws Exception {
        var local = Path.of(expand(arguments.text("local_path"))).toAbsolutePath().normalize();
        boolean overwrite = arguments.flag("overwrite", false);
        if (!Files.exists(local, LinkOption.NOFOLLOW_LINKS)) {
            throw new ToolException(local + " does not exist");
        }
        return withFiles(arguments, files -> {
            var remote = absolute(files, arguments.text("remote_path"));
            var count = new long[2];
            uploadTree(files, local, remote, overwrite, count, 0);
            return "Uploaded " + count[0] + " file(s), " + count[1] + " bytes, to " + remote + ".";
        });
    }

    private static void uploadTree(RemoteFiles files, Path local, String remote, boolean overwrite, long[] count,
                                   int depth) throws IOException, ToolException {
        RemoteFiles.checkDepth(depth);
        if (Files.isSymbolicLink(local)) {
            // Its target may be anywhere: it is not copied.
            return;
        }
        if (Files.isDirectory(local)) {
            var found = files.find(remote);
            if (found.isEmpty()) {
                files.makeFolder(remote);
            } else if (!found.get().folder()) {
                throw new ToolException(remote + " exists and is not a folder");
            }
            try (var children = Files.list(local)) {
                for (var child : children.sorted().toList()) {
                    uploadTree(files, child, RemoteFiles.join(remote, RemoteFile.checkName(
                            child.getFileName().toString())), overwrite, count, depth + 1);
                }
            }
            return;
        }
        if (!Files.isRegularFile(local)) {
            return;
        }
        long size = Files.size(local);
        try (var input = Files.newInputStream(local)) {
            put(files, remote, input, size, overwrite, localPermissions(local),
                    Optional.of(Files.getLastModifiedTime(local).toInstant()));
        }
        count[0]++;
        count[1] += size;
    }

    private static int localPermissions(Path file) {
        try {
            int bits = 0;
            for (var permission : Files.getPosixFilePermissions(file)) {
                bits |= 1 << (8 - permission.ordinal());
            }
            return bits;
        } catch (IOException | UnsupportedOperationException _) {
            return 0644;
        }
    }

    private String download(McpProtocol.Arguments arguments) throws Exception {
        var local = Path.of(expand(arguments.text("local_path"))).toAbsolutePath().normalize();
        boolean overwrite = arguments.flag("overwrite", false);
        return withFiles(arguments, files -> {
            var remote = absolute(files, arguments.text("remote_path"));
            var file = existing(files, remote);
            var count = new long[2];
            downloadTree(files, file, local, overwrite, count, 0);
            return "Downloaded " + count[0] + " file(s), " + count[1] + " bytes, to " + local + ".";
        });
    }

    private static void downloadTree(RemoteFiles files, RemoteFile file, Path local, boolean overwrite, long[] count,
                                     int depth) throws IOException, ToolException {
        RemoteFiles.checkDepth(depth);
        if (file.link()) {
            if (depth > 0) {
                return;
            }
            // The file asked for by its name is copied through its link.
            var target = files.resolve(file.path());
            file = existing(files, target);
        }
        if (file.folder()) {
            if (Files.exists(local, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(local, LinkOption.NOFOLLOW_LINKS)) {
                throw new ToolException(local + " exists and is not a folder");
            }
            Files.createDirectories(local);
            for (var child : files.list(file.path())) {
                downloadTree(files, child, local.resolve(child.name()), overwrite, count, depth + 1);
            }
            return;
        }
        if (!file.regular()) {
            return;
        }
        if (Files.exists(local, LinkOption.NOFOLLOW_LINKS) && !overwrite) {
            throw new ToolException(local + " already exists: set overwrite to replace it");
        }
        var parent = local.getParent();
        Files.createDirectories(parent);
        var temporary = Files.createTempFile(parent, ".tessilla-", ".part");
        try {
            try (var input = files.read(file.path()); var output = Files.newOutputStream(temporary)) {
                count[1] += input.transferTo(output);
            }
            Files.setLastModifiedTime(temporary, java.nio.file.attribute.FileTime.from(file.modified()));
            setLocalPermissions(temporary, file.permissions());
            Files.move(temporary, local, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        count[0]++;
    }

    private static void setLocalPermissions(Path file, int bits) {
        var permissions = java.util.EnumSet.noneOf(PosixFilePermission.class);
        for (var permission : PosixFilePermission.values()) {
            if ((bits & (1 << (8 - permission.ordinal()))) != 0) {
                permissions.add(permission);
            }
        }
        try {
            Files.setPosixFilePermissions(file, Set.copyOf(permissions));
        } catch (IOException | UnsupportedOperationException _) {
            // The default ones are fine.
        }
    }

    private static String expand(String path) {
        return UserDirectories.expandTilde(path.strip());
    }

    // --- Terminals for the user ---

    /** Closes every connection and shell opened by the assistant. */
    @Override
    public void close() {
        List<Shell> openShells;
        List<Connection> open;
        synchronized (this) {
            openShells = List.copyOf(shells.values());
            open = List.copyOf(connections.values());
            shells.clear();
            connections.clear();
        }
        openShells.forEach(shell -> shell.buffer().close());
        open.forEach(connection -> connection.session().close());
    }
}
