package app.tessilla.mcp;

import app.tessilla.terminal.TerminalSession;

import java.util.List;

/**
 * What an assistant can do with the tabs and the terminals that the user sees: open and close them,
 * put one beside another, move them, read what is on the screen and type into it. In short, what the
 * user does with the mouse and the keyboard.
 */
public final class TerminalTools {

  /**
   * How many lines {@code read_terminal} returns when the assistant does not choose.
   */
  private static final int DEFAULT_LINES = 200;
  private static final int MAX_LINES = 5000;
  /**
   * Where a new terminal can go beside another one.
   */
  private static final List<String> SIDES = List.of("right", "left", "above", "below");

  /**
   * The tabs and the panes of the open windows. Every call waits for the interface.
   */
  public interface Workspaces {

    /**
     * A terminal in a pane.
     */
    record Pane(String id, String tab, int window, String title, boolean focused, boolean busy,
                boolean ended) {
    }

    /**
     * A tab with its terminals, in the order in which they are on the screen.
     */
    record Tab(String id, int window, String name, boolean shown, List<Pane> panes) {
    }

    /**
     * Every tab of every window, in the order of the windows.
     */
    List<Tab> tabs() throws ToolException;

    /**
     * Opens a session in a new tab of the window used last.
     */
    Pane openTab(TerminalSession.Factory factory) throws ToolException;

    /**
     * Opens a session in a new tab, like {@link #openTab}, with the file manager shown once connected.
     */
    Pane openFiles(TerminalSession.Factory factory) throws ToolException;

    /**
     * Opens a session beside a pane, on the given side.
     */
    Pane split(String pane, String side, TerminalSession.Factory factory) throws ToolException;

    /**
     * Shows the tab of a pane and gives it the keyboard.
     */
    void focus(String pane) throws ToolException;

    /**
     * Closes a pane, asking the user if that interrupts a program.
     */
    void closePane(String pane) throws ToolException;

    /**
     * Closes a tab with all its panes, asking the user if that interrupts a program.
     */
    void closeTab(String tab) throws ToolException;

    /**
     * Moves a pane into the tab with that id, or to {@code new_tab} or {@code new_window}.
     */
    void move(String pane, String where) throws ToolException;

    /**
     * Renames a tab; an empty name gives it back the title of its terminal.
     */
    void renameTab(String tab, String name) throws ToolException;

    /**
     * The last lines of what a terminal shows, scrollback included.
     */
    String read(String pane, int lines) throws ToolException;

    /**
     * Types text in a terminal, as the user would.
     */
    void write(String pane, String text, boolean enter) throws ToolException;
  }

  /**
   * Turns the name of a host, or "local", into the session to open.
   */
  @FunctionalInterface
  public interface Sessions {
    TerminalSession.Factory of(String host) throws Exception;
  }

  private final Workspaces workspaces;
  private final Sessions sessions;

  public TerminalTools(Workspaces workspaces, Sessions sessions) {
    this.workspaces = workspaces;
    this.sessions = sessions;
  }

  /**
   * What to tell the assistant about these tools, after the ones about hosts and files.
   */
  static String instructions() {
    return """
        The tools whose name ends in _terminal or _tab work on what the user sees: the tabs \
        of Tessilla and the terminals in them. Start with list_terminals to get the ids. A \
        terminal opened this way belongs to the user: it keeps running, it is not closed by \
        disconnect, and write_terminal types in it as the user would, so prefer run_command \
        when you only need the output of a command.""";
  }

  public List<Tool> tools() {
    return List.of(
        Tool.named("list_terminals", "Lists the windows, the tabs and the terminals that the "
                + "user has open, with the id of each one, its title, whether a program is "
                + "running in it and whether its session has ended.")
            .reading(_ -> list()),
        Tool.named("open_terminal", "Opens a terminal to a host in a new tab of Tessilla, where "
                + "the user sees it. Returns the id of the new terminal.")
            .text("host", "Name or id of a saved host, [user@]host[:port], or \"local\"", true)
            .changing(this::openTab),
        Tool.named("open_files", "Opens the file manager of Tessilla on a host, in a new tab where "
                + "the user sees it: the files of this computer beside those of the host, to browse "
                + "and move with the mouse. Use it when the user wants to look at the files "
                + "themselves; to read or change a file, use the file tools. Returns the id of the "
                + "terminal of the new tab.")
            .text("host", "Name or id of a saved host, or [user@]host[:port]", true)
            .changing(this::openFiles),
        Tool.named("split_terminal", "Opens a terminal beside another one, in the same tab, so "
                + "that the user sees both. Returns the id of the new terminal.")
            .text("terminal", "Id of the terminal to put it beside", true)
            .text("host", "Name or id of a saved host, [user@]host[:port], or \"local\"", true)
            .choice("side", "Where to put it; right by default", SIDES)
            .changing(this::split),
        Tool.named("focus_terminal", "Shows the tab of a terminal and gives it the keyboard, so "
                + "the user looks at it.")
            .text("terminal", "Id of the terminal", true)
            .changing(this::focus),
        Tool.named("read_terminal", "Returns what a terminal shows, the scrollback included: the "
                + "last lines, as the user reads them.")
            .text("terminal", "Id of the terminal", true)
            .number("lines", "How many lines from the end; " + DEFAULT_LINES + " by default")
            .reading(this::read),
        Tool.named("write_terminal", "Types text in a terminal of the user, as the keyboard "
                + "would. With enter, the line is run. Whatever is running in that terminal "
                + "receives the text, so check with read_terminal what is waiting there.")
            .text("terminal", "Id of the terminal", true)
            .text("text", "What to type", true)
            .flag("enter", "Whether to press Enter after the text; true by default")
            .changing(this::write),
        Tool.named("move_terminal", "Moves a terminal into another tab, into a new tab or into a "
                + "new window. The session is not interrupted.")
            .text("terminal", "Id of the terminal", true)
            .text("to", "Id of a tab, or \"new_tab\" or \"new_window\"", true)
            .changing(this::move),
        Tool.named("rename_tab", "Gives a tab a name of its own. An empty name gives it back the "
                + "title of the terminal it shows.")
            .text("tab", "Id of the tab", true)
            .text("name", "The new name, or empty", true)
            .changing(this::renameTab),
        Tool.named("close_terminal", "Closes one terminal of the user, with its session. If a "
                + "program is running in it, Tessilla asks the user first.")
            .text("terminal", "Id of the terminal", true)
            .destructive(this::closeTerminal),
        Tool.named("close_tab", "Closes a tab of the user with all its terminals. If a program is "
                + "running in one of them, Tessilla asks the user first.")
            .text("tab", "Id of the tab", true)
            .destructive(this::closeTab));
  }

  private String list() throws ToolException {
    var tabs = workspaces.tabs();
    if (tabs.isEmpty()) {
      return "No window is open.";
    }
    var text = new StringBuilder();
    int window = -1;
    for (var tab : tabs) {
      if (tab.window() != window) {
        window = tab.window();
        text.append("Window ").append(window).append(":\n");
      }
      text.append("- tab ").append(tab.id());
      if (!tab.name().isEmpty()) {
        text.append(" \"").append(tab.name()).append('"');
      }
      if (tab.shown()) {
        text.append("  [shown]");
      }
      text.append('\n');
      for (var pane : tab.panes()) {
        text.append("    - terminal ").append(pane.id()).append("  ").append(pane.title());
        if (pane.focused()) {
          text.append("  [has the keyboard]");
        }
        if (pane.busy()) {
          text.append("  [a program is running]");
        }
        if (pane.ended()) {
          text.append("  [session ended]");
        }
        text.append('\n');
      }
    }
    return text.toString();
  }

  private String openTab(McpProtocol.Arguments arguments) throws Exception {
    var pane = workspaces.openTab(sessions.of(arguments.text("host")));
    return "Opened terminal " + pane.id() + " in the new tab " + pane.tab() + ". The connection "
        + "starts there and can still fail: read_terminal says what happened.";
  }

  private String openFiles(McpProtocol.Arguments arguments) throws Exception {
    var host = arguments.text("host");
    if (host.strip().equalsIgnoreCase("local")) {
      throw new ToolException("The file manager shows the files of a host beside those of this "
          + "computer: name a host");
    }
    var pane = workspaces.openFiles(sessions.of(host));
    return "Opened the file manager in the new tab " + pane.tab() + ", terminal " + pane.id() + ". It "
        + "shows the files once connected; the connection can still fail: read_terminal says "
        + "what happened.";
  }

  private String split(McpProtocol.Arguments arguments) throws Exception {
    var side = arguments.text("side", "right");
    if (!SIDES.contains(side)) {
      throw new ToolException("The side must be one of " + String.join(", ", SIDES));
    }
    var pane = workspaces.split(arguments.text("terminal"), side, sessions.of(arguments.text("host")));
    return "Opened terminal " + pane.id() + " " + side + " of " + arguments.text("terminal")
        + ", in the tab " + pane.tab() + ". The connection starts there and can still fail: "
        + "read_terminal says what happened.";
  }

  private String focus(McpProtocol.Arguments arguments) throws ToolException {
    var pane = arguments.text("terminal");
    workspaces.focus(pane);
    return "The user is now looking at terminal " + pane + ".";
  }

  private String read(McpProtocol.Arguments arguments) throws ToolException {
    int lines = arguments.number("lines", DEFAULT_LINES, 1, MAX_LINES);
    var text = workspaces.read(arguments.text("terminal"), lines);
    return text.isBlank() ? "The terminal is empty." : text;
  }

  private String write(McpProtocol.Arguments arguments) throws ToolException {
    var pane = arguments.text("terminal");
    boolean enter = arguments.flag("enter", true);
    workspaces.write(pane, arguments.text("text"), enter);
    return "Typed in terminal " + pane + (enter ? " and pressed Enter." : ", without Enter.")
        + " Use read_terminal to see what it answers.";
  }

  private String move(McpProtocol.Arguments arguments) throws ToolException {
    var pane = arguments.text("terminal");
    var where = arguments.text("to");
    workspaces.move(pane, where);
    return switch (where) {
      case "new_tab" -> "Moved terminal " + pane + " into a new tab.";
      case "new_window" -> "Moved terminal " + pane + " into a new window.";
      default -> "Moved terminal " + pane + " into the tab " + where + ".";
    };
  }

  private String renameTab(McpProtocol.Arguments arguments) throws ToolException {
    var tab = arguments.text("tab");
    var name = arguments.text("name").strip();
    workspaces.renameTab(tab, name);
    return name.isEmpty() ? "The tab " + tab + " takes the title of its terminal again."
        : "The tab " + tab + " is now called \"" + name + "\".";
  }

  private String closeTerminal(McpProtocol.Arguments arguments) throws ToolException {
    var pane = arguments.text("terminal");
    workspaces.closePane(pane);
    return "Closed terminal " + pane + ", if the user allowed it: check with list_terminals.";
  }

  private String closeTab(McpProtocol.Arguments arguments) throws ToolException {
    var tab = arguments.text("tab");
    workspaces.closeTab(tab);
    return "Closed the tab " + tab + ", if the user allowed it: check with list_terminals.";
  }
}
