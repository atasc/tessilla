# Tessilla

[![Build](https://github.com/atasc/tessilla/actions/workflows/build.yml/badge.svg)](https://github.com/atasc/tessilla/actions/workflows/build.yml)

A terminal and SSH manager for the desktop, written in Java 27 with JavaFX.

Website: [tessilla.app](https://tessilla.app)

Tessilla keeps local shells and SSH sessions in tabs and splits that you rearrange by dragging them,
in one window or in several. Beside an SSH terminal it opens a file manager for the remote host, so
you can browse, edit and transfer files over SFTP or SCP while you work in the shell. Saved hosts
keep their credentials in an encrypted vault, their forwarded ports, their colors and the command
that each new terminal starts with.

The terminal itself is [Ghostty](https://ghostty.org), embedded through
[GhosttyFX](https://github.com/vlaaad/ghosttyfx): programs that use the mouse, OSC sequences, links
and the clipboard behave as they do in a native terminal.

Tessilla is still before version 1.0: it is used every day on Linux, and everything below works, but
the version number is going to keep moving.

Until version 0.28 Tessilla was called Tessera. At its first start it moves the folders of Tessera
(`~/.config/tessera` and the others) to its own, so hosts, vault and settings stay as they were.

## Download

Download the [latest release](https://github.com/atasc/tessilla/releases/latest) or browse
[all releases](https://github.com/atasc/tessilla/releases). Each package includes
its own Java runtime, so nothing else needs to be installed.

| System                     | Package                              |
|----------------------------|--------------------------------------|
| Ubuntu, Debian, Linux Mint | `tessilla_<version>_amd64.deb`       |
| Fedora, RHEL               | `tessilla-<version>-1.x86_64.rpm`    |
| macOS, Apple Silicon       | `Tessilla-<version>-macos-arm64.dmg` |
| macOS, Intel               | `Tessilla-<version>-macos-x64.dmg`   |
| Windows                    | `Tessilla-<version>.exe`             |

For example, to install the Tessilla 0.40.11 package on Ubuntu, run

```bash
sudo apt install ./tessilla_0.40.11_amd64.deb
```

Linux is where Tessilla is used every day; the packages for macOS and Windows are built the same way,
but are not tested yet.

## What it does

**Terminals, tabs and panes.** Split in four directions, drag a pane next to another or onto another
tab, move a pane or a tab to another window — the session is never restarted. Panes and tabs can be
renamed, maximized and reached with the keyboard; every shortcut can be changed. Closing the last tab
leaves a new local terminal, so a window is not lost by closing what is in it. The layout is restored
at the next start.

**SSH.** Agent, keys, passwords and interactive logins with MFA; `known_hosts` with the usual checks;
one jump host per connection; reconnection after a drop. Terminals on the same host share one
connection unless you turn that off, so a split does not ask to log in again. Ports are forwarded
locally, remotely or dynamically (SOCKS), saved per host or opened while you work.

**Saved hosts.** Groups, search, favorites and recent connections, plus quick connect with
`user@host:port`. A menu beside the tabs connects to a saved host without opening the list. Hosts can
be imported from `~/.ssh/config` and from [Tabby](https://github.com/Eugeny/tabby), vault included.

**Files.** Local and remote files side by side, with SFTP or with SCP through a shell of your choice
(`sudo su -`, for example). Copy many files at once, resume interrupted transfers, edit remote text
and permissions, compare and synchronize folders, browse both sides together, open files in your own
editor and follow everything in the operation log.

**Amazon S3.** The **☁** button beside the tabs opens the buckets of an account in a tab, beside the
local files, with the same transfers, editors and log as the files of a host. It works with Amazon S3
and with services compatible with it, such as MinIO. Accounts are added in **Settings → Amazon S3**,
with the name of a profile of the AWS CLI or with keys, which are saved in a file that only you can
read. **Copy temporary link…** in the menu of a file gives an address from which anyone can download
it, without an account, for an hour, a day or a week; nothing changes on the bucket. **Permissions…**
(F9) shows who can use buckets and files, their access control lists: owner, any AWS user and anyone,
with **Make public** and **Make private**. For a folder they change on all the files inside it. Buckets
with these lists turned off, as the new ones of Amazon S3, are said to be so: only their policy decides.

**Vault.** Passwords and passphrases are encrypted with AES-256-GCM, with a key derived from a master
password with Argon2id. The vault locks by hand, after a while without using Tessilla and when Tessilla
closes; it can also be unlocked with a fingerprint. Settings, hosts and the vault are exported in one
file and imported on another computer; the preferences alone can be kept in sync through a WebDAV
server.

**Appearance and language.** Light and dark themes, color schemes for the terminals and a scheme of
its own for each host. The interface is in Italian and in English, and follows the language of the
system.

## Claude and other assistants (MCP)

Tessilla can act as an [MCP](https://modelcontextprotocol.io) server: an assistant opens connections to
the saved hosts, runs commands, uses interactive shells, and reads, edits and transfers files, with the
credentials of the vault. Host keys, passwords and confirmations are always asked for inside Tessilla,
never through the assistant.

It also works with the tabs you see, as you would: it opens a terminal in a new tab or beside another
one, moves, renames and closes them, reads what a terminal shows and types in it. So you can ask for
"the logs of the two web servers side by side" and then keep using those terminals yourself.

The simplest way is to chat with Claude inside Tessilla: the **✦** button beside the tabs (or
`Ctrl+Shift+B`) opens a panel next to the terminals, already connected to Tessilla. Claude shows the
tools it uses and asks in the panel before running a command, with **Allow**, **Always allow** or
**Deny**. It needs [Claude Code](https://claude.com/claude-code) installed; if you are not signed in,
the panel says so and offers to sign in in a tab.

To use Tessilla from a Claude Code running elsewhere:

1. Open **Settings → Claude**, turn the server on and save.
2. Press **Copy the command** and run it in a terminal:

   ```bash
   claude mcp add --transport http --scope user tessilla http://127.0.0.1:47821/mcp --header "Authorization: Bearer <token>"
   ```

3. In Claude Code, `/mcp` lists the tools of Tessilla. Tessilla must be open.

The server listens on the loopback address only. The token gives access to every saved host: keep it
secret, and make a new one from the same tab when you need to. **Show activity** lists every tool that
was used, with its arguments, duration and outcome; the same goes to
`~/.local/state/tessilla/mcp-activity.log`. Clients that only speak `stdio`, like Claude Desktop, can
reach it through a bridge such as `npx mcp-remote`.

## Requirements

- Linux x86_64. The packaging tasks for macOS and Windows exist, but are not tested yet
- JDK 27, with `JAVA_HOME` set
- The `./gradlew` wrapper; a Gradle installation is not needed
- Xvfb to run the tests (`sudo apt install xvfb`)

## Building and running

```bash
./gradlew build
```

```bash
./gradlew run
```

The tests open their windows on an invisible screen (Xvfb), so they never take the focus. Add
`-PtestDisplay=desktop` to watch them, or run some of them only:

```bash
./gradlew test --tests '*SettingsTabsTest'
```

From VS Code, open the project folder and start the **Tessilla** configuration with `F5`: before each
start, Gradle writes the Java options it needs in `build/ide/java.args`.

A `.deb` package, in `build/distributions`:

```bash
./gradlew packageDeb
```

It includes the JDK used for the build; `-PruntimeJdk=/path/to/jdk` chooses another one. The package
is made for Ubuntu 24.04 and Linux Mint 22; M5 in the plan lists what is still open about it.

The Linux packages start in about half the time thanks to an AOT cache (Project Leyden). Before they
are built, Tessilla runs once on an invisible screen with `-Dtessilla.aotTraining=true`: it opens a
terminal, a tab, the settings and the hosts, and quits. Java records what ran and writes it in
`lib/app/tessilla.aot`. This takes a few seconds and needs Xvfb, like the tests. If it fails, Gradle
warns and builds the packages without the cache; `-PnoAotCache` skips it.

To verify a local build, run `packaging/check-deb-aot.sh build/distributions/tessilla_*.deb` with
one package in that folder. It extracts the package into a temporary directory, runs it under Xvfb
and checks that the JVM loaded Tessilla classes from the cache. It needs `xvfb-run` and `xauth`.

## Documentation

The [Linux performance report](docs/performance.md) covers startup, terminal output, saved SSH
sessions and large file selections.

[`docs/PIANO.md`](docs/PIANO.md) is the development plan: decisions, architecture, what each milestone
covers, the shortcuts and what is still open. It is written in Italian.

[`docs/PLUGIN.md`](docs/PLUGIN.md) explains how to write a plugin, which adds commands, buttons, side
panels, tabs, settings pages and files of other services; [`examples/hello`](examples/hello) is a minimal one. Plugins are
managed in **Settings → Plugins**.

## Contributing

Issues and pull requests are welcome: [CONTRIBUTING.md](CONTRIBUTING.md) says how the code is
written, what the tests expect and what to put in a report. Security problems go through
[SECURITY.md](SECURITY.md), privately, not in a public issue.

## License

Copyright 2026 Andrea Tasca.

Tessilla is free software, released under the [GNU General Public License version 3](LICENSE) only
(GPL-3.0-only). You can use, study, change and share it; whoever conveys it, changed or not, must
convey its source under the same license. [NOTICE](NOTICE) has the details:

- the license covers the whole program, the plugin API included: a plugin is a work based on
  Tessilla, and it can be conveyed only under the GPL version 3;
- an additional permission allows combining Tessilla with pty4j, which is under the Eclipse Public
  License 1.0;
- the name "Tessilla" and its logo are not under the GPL: a modified version must use another name
  and another logo.

The libraries it uses keep their own licenses, whose copies are in `packaging/licenses` and in the
packages that the build produces.
