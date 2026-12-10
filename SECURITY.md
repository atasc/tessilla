# Security policy

Tessilla holds SSH credentials and opens connections on your behalf, so security reports are welcome
and taken seriously.

## Reporting a vulnerability

Please report privately, not in a public issue: use **Security → Report a vulnerability** on the
GitHub repository, which opens a private advisory only the maintainer can read. If that form is not
available to you, open a public issue that asks for a private channel, without any detail of the
problem.

Useful in a report: what an attacker can do, what they need first (a hostile server, a file they can
write, a program running as the same user…), and the steps or the code to reproduce it. A patch is
welcome but not required.

You can expect an answer within a week. The fix lands in `main` and in the next release, and the
advisory credits you unless you prefer otherwise. Please give the fix a reasonable time before you
publish the details.

## Which versions get fixes

Tessilla is before its first release: fixes go into `main` and into the next version. Older versions
get nothing.

## What Tessilla protects, and what it does not

This is the line the project draws, so you know what counts as a vulnerability:

- **The vault** protects the secrets **on disk**: they are encrypted with AES-256-GCM and a key
  derived from the master password with Argon2id, and the file is readable only by its owner. It does
  not protect against a hostile program running as the same user: while the vault is unlocked the key
  is in memory, and the JVM and the libraries may keep copies of what passes through them. The master
  password cannot be recovered.
- **SSH host keys** are checked against `known_hosts`. A changed key closes the connection, and there
  is no button to ignore it. A report that shows a way around these checks is a vulnerability.
- **The MCP server for the assistants** is off by default. When it is on it listens on the loopback
  address only and requires a bearer token, which is stored in a file readable only by its owner and
  is never exported. That token gives access to every saved host, as the settings say. Reaching the
  server from another machine, or without the token, is a vulnerability.
- **Secrets** must never reach a log, an error message, a `toString()`, a backup that is not
  encrypted or an exported file. Any place where one leaks is a vulnerability, even without an
  attacker in the picture.
- **Files on a remote host** are handled by SFTP and SCP: names sent by the server cannot escape the
  chosen folder, and links are not followed during a transfer. A path that escapes is a
  vulnerability.
- **Not in scope:** anything that needs a program already running as your user, a desktop where
  another user can read your session, or a JDK, a library or an SSH server with a known problem of
  its own — report those to them, and tell us if Tessilla should work around it.

[`docs/PIANO.md`](docs/PIANO.md), in Italian, describes these choices and their known limits in
detail.
