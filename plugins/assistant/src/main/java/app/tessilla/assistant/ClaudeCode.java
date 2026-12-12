package app.tessilla.assistant;

import app.tessilla.plugin.api.AssistantServer.Server;
import app.tessilla.plugin.api.PluginStore;
import app.tessilla.plugin.api.Program;
import tools.jackson.databind.node.JsonNodeFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

import static app.tessilla.assistant.Strings.tr;

/**
 * Claude Code, the assistant of Anthropic, in a terminal of Tessilla. It is given the server of
 * Tessilla at once, so it can use the saved hosts without any setup. Claude Code must be installed
 * and signed in: Tessilla only starts it.
 */
public final class ClaudeCode {

  /**
   * The key of these sessions, to open them again after a restart.
   */
  public static final String KEY = "claude";

  private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

  /**
   * On Windows the installer writes claude.exe, and npm a claude.cmd that starts Node.
   */
  private static final List<String> PROGRAMS = WINDOWS ? List.of("claude.exe", "claude.cmd") : List.of("claude");

  /**
   * Where the installers of Claude Code put it, for when Tessilla is not started from a shell.
   */
  private static final List<String> USUAL_PLACES = WINDOWS
      ? List.of(".local/bin", ".claude/local", "AppData/Roaming/npm", ".volta/bin", ".bun/bin")
      : List.of(".local/bin", ".claude/local", ".npm-global/bin", ".volta/bin", ".bun/bin");

  static final String CONTEXT = "You are running inside Tessilla, an SSH client. To work on remote hosts, "
      + "use the tools of the tessilla MCP server (list_hosts, connect, run_command, read_file, edit_file, "
      + "upload, download...) rather than running ssh or scp yourself: they use the hosts, keys and "
      + "passwords saved in Tessilla, and Tessilla asks the user when needed. When the user has to choose "
      + "among options, ask with AskUserQuestion rather than listing them in the answer: Tessilla shows them "
      + "as buttons.";

  private final Path configFile;
  private final Supplier<Optional<Server>> server;
  private final Supplier<Optional<Path>> program;
  private final Writer writer;
  private final Supplier<Choice> choice;

  /**
   * The model and the effort that the user chose; each one empty for the choice of Claude Code.
   */
  record Choice(String model, String effort) {

    static final Choice DEFAULT = new Choice("", "");

    /**
     * The arguments of Claude Code that ask for them.
     */
    List<String> arguments() {
      var arguments = new ArrayList<String>();
      if (!model.isBlank()) {
        arguments.addAll(List.of("--model", model.strip()));
      }
      if (!effort.isBlank()) {
        arguments.addAll(List.of("--effort", effort.strip()));
      }
      return arguments;
    }
  }

  /**
   * Writes a file that only its owner can read, see {@link PluginStore#writePrivately}.
   */
  interface Writer {
    void write(Path file, byte[] contents) throws IOException;
  }

  /**
   * @param configFile where to write how to reach the server, which holds the token
   * @param server     the running server, or empty to start Claude without Tessilla's tools
   * @param writer     writes the configuration so that only the user can read it
   */
  ClaudeCode(Path configFile, Supplier<Optional<Server>> server, Supplier<Optional<Path>> program,
             Writer writer) {
    this(configFile, server, program, writer, () -> Choice.DEFAULT);
  }

  /**
   * @param choice the model and the effort, read at every start: a change applies to new conversations
   */
  ClaudeCode(Path configFile, Supplier<Optional<Server>> server, Supplier<Optional<Path>> program,
             Writer writer, Supplier<Choice> choice) {
    this.configFile = configFile;
    this.server = server;
    this.program = program;
    this.writer = writer;
    this.choice = choice;
  }

  /**
   * @param stateFolder where the configuration for the server is written
   */
  static ClaudeCode ofUser(Path stateFolder, Supplier<Optional<Server>> server, PluginStore store,
                           Supplier<Choice> choice) {
    return new ClaudeCode(stateFolder.resolve("claude-mcp.json"), server,
        () -> find(System.getenv("PATH"), home()), store::writePrivately, choice);
  }

  /**
   * The home of the user, where Claude works, as in the terminals.
   */
  static Path home() {
    return Path.of(System.getProperty("user.home"));
  }

  /**
   * Finds the program in the path, then where its installers put it.
   */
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

  /**
   * Says how to install Claude Code on this system.
   */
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
    command.addAll(choice.get().arguments());
    if (running.isPresent()) {
      var file = panel ? panelConfigFile() : configFile;
      writeConfig(file, running.get().url(), panel ? running.get().panelToken() : running.get().token());
      command.addAll(List.of("--mcp-config", file.toString()));
      if (!running.get().otherServers()) {
        // Only the server of Tessilla. Without this, Claude Code also starts every MCP server
        // in the configuration of the user: each one is a program of its own, started again
        // for every conversation, and some are heavy. On the computer of the author they
        // added about 400 MiB each time, one of them by starting a browser.
        command.add("--strict-mcp-config");
      }
      command.addAll(List.of("--append-system-prompt", CONTEXT));
    }
    return command;
  }

  /**
   * Beside the file of the terminals, which may be open at the same time.
   */
  Path panelConfigFile() {
    return configFile.resolveSibling("claude-panel-mcp.json");
  }

  /**
   * Without a terminal: messages, tools and permissions go through JSON, one per line.
   */
  static final List<String> CHAT_OPTIONS = List.of("-p", "--input-format", "stream-json", "--output-format",
      // Also the questions of AskUserQuestion arrive as permissions: the panel shows their options.
      "stream-json", "--verbose", "--include-partial-messages", "--permission-prompt-tool", "stdio");

  /**
   * A conversation for the panel, in the home folder, like the terminals.
   */
  ClaudeChat chat(Consumer<ClaudeChat.Event> listener) {
    return new ClaudeChat(resume -> {
      var claude = program.get().orElseThrow(ClaudeCode::notInstalled);
      var command = command(claude, server.get(), true);
      command.addAll(CHAT_OPTIONS);
      command.addAll(resume);
      return new ProcessBuilder(command).directory(home().toFile()).start();
    }, listener);
  }

  private void writeConfig(Path file, String url, String token) throws IOException {
    var nodes = JsonNodeFactory.instance;
    var root = nodes.objectNode();
    var tessilla = root.putObject("mcpServers").putObject("tessilla");
    tessilla.put("type", "http");
    tessilla.put("url", url);
    tessilla.putObject("headers").put("Authorization", "Bearer " + token);
    writer.write(file, Json.MAPPER.writeValueAsBytes(root));
  }

  /**
   * Signs in to Claude in a terminal: the program shows a link, and waits for the browser.
   *
   * @param signedIn runs, on a background thread, when the sign-in succeeded
   */
  Program signIn(Runnable signedIn) {
    return new Program() {
      @Override
      public List<String> command() throws IOException {
        var claude = program.get().orElseThrow(ClaudeCode::notInstalled);
        return List.of(claude.toString(), "auth", "login");
      }

      @Override
      public String title() {
        return tr("claudeCode.signInTitle");
      }

      @Override
      public IntConsumer onExit() {
        return code -> {
          if (code == 0) {
            signedIn.run();
          }
        };
      }
    };
  }

  /**
   * Opens Claude in a terminal.
   */
  Program program() {
    return new Program() {
      @Override
      public List<String> command() throws IOException {
        var claude = program.get().orElseThrow(ClaudeCode::notInstalled);
        return ClaudeCode.this.command(claude, server.get());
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
