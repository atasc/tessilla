package app.tessera.mcp;

import app.tessera.storage.PrivateFile;
import app.tessera.storage.UserDirectories;
import app.tessera.terminal.LocalTerminal;
import app.tessera.terminal.TerminalSession;
import app.tessera.terminal.UserPrompts;
import tools.jackson.databind.node.JsonNodeFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static app.tessera.i18n.Texts.tr;

/**
 * Claude Code, the assistant of Anthropic, in a terminal of Tessera. It is given the server of
 * Tessera at once, so it can use the saved hosts without any setup. Claude Code must be installed
 * and signed in: Tessera only starts it.
 */
public final class ClaudeCode {

    /** The key of these sessions, to open them again after a restart. */
    public static final String KEY = "claude";

    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

    /** On Windows the installer writes claude.exe, and npm a claude.cmd that starts Node. */
    private static final List<String> PROGRAMS = WINDOWS ? List.of("claude.exe", "claude.cmd") : List.of("claude");

    /** Where the installers of Claude Code put it, for when Tessera is not started from a shell. */
    private static final List<String> USUAL_PLACES = WINDOWS
            ? List.of(".local/bin", ".claude/local", "AppData/Roaming/npm", ".volta/bin", ".bun/bin")
            : List.of(".local/bin", ".claude/local", ".npm-global/bin", ".volta/bin", ".bun/bin");

    static final String CONTEXT = "You are running inside Tessera, an SSH client. To work on remote hosts, "
            + "use the tools of the tessera MCP server (list_hosts, connect, run_command, read_file, edit_file, "
            + "upload, download...) rather than running ssh or scp yourself: they use the hosts, keys and "
            + "passwords saved in Tessera, and Tessera asks the user when needed.";

    /**
     * Where Tessera's server is, while it runs.
     *
     * @param panelToken   for the panel only, which asks the user before each tool: with it, Tessera
     *                     does not ask again before connecting
     * @param otherServers whether Claude also reaches the MCP servers of the user, see
     *                     {@link McpSettings#otherServers()}
     */
    public record Server(String url, String token, String panelToken, boolean otherServers) {
    }

    private final Path configFile;
    private final Supplier<Optional<Server>> server;
    private final Supplier<Optional<Path>> program;

    /**
     * @param configFile where to write how to reach the server, which holds the token
     * @param server     the running server, or empty to start Claude without Tessera's tools
     */
    public ClaudeCode(Path configFile, Supplier<Optional<Server>> server, Supplier<Optional<Path>> program) {
        this.configFile = configFile;
        this.server = server;
        this.program = program;
    }

    public static ClaudeCode ofUser(Supplier<Optional<Server>> server) {
        return new ClaudeCode(UserDirectories.state().resolve("claude-mcp.json"), server,
                () -> find(System.getenv("PATH"), UserDirectories.home()));
    }

    /** Finds the program in the path, then where its installers put it. */
    static Optional<Path> find(String path, Path home) {
        var folders = new ArrayList<Path>();
        if (path != null) {
            for (var folder : path.split(File.pathSeparator)) {
                if (!folder.isBlank()) {
                    folders.add(Path.of(folder));
                }
            }
        }
        USUAL_PLACES.forEach(place -> folders.add(home.resolve(place)));
        return folders.stream().flatMap(folder -> PROGRAMS.stream().map(folder::resolve))
                .filter(file -> Files.isRegularFile(file) && Files.isExecutable(file))
                .findFirst();
    }

    /** Says how to install Claude Code on this system. */
    private static IOException notInstalled() {
        return new IOException(tr(WINDOWS ? "claudeCode.notInstalledWindows" : "claudeCode.notInstalled"));
    }

    /**
     * The command that starts Claude. The token is written in a file readable only by the user,
     * because the arguments of a program can be seen by every user of the computer.
     */
    List<String> command(Path claude, Optional<Server> running) throws IOException {
        return command(claude, running, false);
    }

    List<String> command(Path claude, Optional<Server> running, boolean panel) throws IOException {
        var command = new ArrayList<String>();
        command.add(claude.toString());
        if (running.isPresent()) {
            var file = panel ? panelConfigFile() : configFile;
            writeConfig(file, running.get().url(), panel ? running.get().panelToken() : running.get().token());
            command.addAll(List.of("--mcp-config", file.toString()));
            if (!running.get().otherServers()) {
                // Only the server of Tessera. Without this, Claude Code also starts every MCP server
                // in the configuration of the user: each one is a program of its own, started again
                // for every conversation, and some are heavy. On the computer of the author they
                // added about 400 MiB each time, one of them by starting a browser.
                command.add("--strict-mcp-config");
            }
            command.addAll(List.of("--append-system-prompt", CONTEXT));
        }
        return command;
    }

    /** Beside the file of the terminals, which may be open at the same time. */
    Path panelConfigFile() {
        return configFile.resolveSibling("claude-panel-mcp.json");
    }

    /** Without a terminal: messages, tools and permissions go through JSON, one per line. */
    static final List<String> CHAT_OPTIONS = List.of("-p", "--input-format", "stream-json", "--output-format",
            "stream-json", "--verbose", "--include-partial-messages", "--permission-prompt-tool", "stdio",
            // Its questions need the interface of the terminal.
            "--disallowedTools", "AskUserQuestion");

    /** A conversation for the panel, in the home folder, like the terminals. */
    public ClaudeChat chat(Consumer<ClaudeChat.Event> listener) {
        return new ClaudeChat(resume -> {
            var claude = program.get().orElseThrow(ClaudeCode::notInstalled);
            var command = command(claude, server.get(), true);
            command.addAll(CHAT_OPTIONS);
            command.addAll(resume);
            return new ProcessBuilder(command).directory(UserDirectories.home().toFile()).start();
        }, listener);
    }

    private static void writeConfig(Path file, String url, String token) throws IOException {
        var nodes = JsonNodeFactory.instance;
        var root = nodes.objectNode();
        var tessera = root.putObject("mcpServers").putObject("tessera");
        tessera.put("type", "http");
        tessera.put("url", url);
        tessera.putObject("headers").put("Authorization", "Bearer " + token);
        PrivateFile.replace(file, McpProtocol.JSON.writeValueAsBytes(root));
    }

    /**
     * Signs in to Claude in a terminal: the program shows a link, and waits for the browser.
     *
     * @param signedIn runs, on a background thread, when the sign-in succeeded
     */
    public TerminalSession.Factory signIn(Runnable signedIn) {
        return new TerminalSession.Factory() {
            @Override
            public TerminalSession open(int columns, int rows, UserPrompts prompts) throws Exception {
                var claude = program.get().orElseThrow(ClaudeCode::notInstalled);
                var terminal = LocalTerminal.open(List.of(claude.toString(), "auth", "login"), columns, rows);
                terminal.ended().thenAccept(code -> {
                    if (code == 0) {
                        signedIn.run();
                    }
                });
                return terminal;
            }

            @Override
            public String title() {
                return tr("claudeCode.signInTitle");
            }
        };
    }

    /** Opens Claude in a terminal. */
    public TerminalSession.Factory factory() {
        return new TerminalSession.Factory() {
            @Override
            public TerminalSession open(int columns, int rows, UserPrompts prompts) throws Exception {
                var claude = program.get().orElseThrow(ClaudeCode::notInstalled);
                return LocalTerminal.open(command(claude, server.get()), columns, rows);
            }

            @Override
            public String title() {
                return "Claude";
            }

            @Override
            public String key() {
                return KEY;
            }

            @Override
            public String restartLabel() {
                return tr("claudeCode.restart");
            }
        };
    }
}
