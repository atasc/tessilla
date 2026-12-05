# Contributing to Tessera

Thank you for taking the time. Tessera is a small project with one maintainer, so the fastest way to
get a change in is to keep it focused and to explain what you saw.

## Before you write code

- **Bugs:** open an issue with what you did, what happened and what you expected, plus your
  distribution, your desktop and the output of `java -version`. For something that happens during a
  connection, the name of the SSH server (OpenSSH, Dropbear, a device…) usually matters.
- **New features:** open an issue first. [`docs/PIANO.md`](docs/PIANO.md) is the development plan and
  says what is already decided, what is left for later and what was left out on purpose; it is written
  in Italian. A change that fits that plan is much easier to merge.
- Small fixes — a typo, a wrong message, an obvious mistake — need no issue: send the pull request.

## Building and testing

```bash
./gradlew build
```

You need a JDK 27 with `JAVA_HOME` set, and Xvfb for the tests (`sudo apt install xvfb`), which run
the real interface on an invisible screen. `-PtestDisplay=desktop` shows those windows on your
desktop, and `--tests '*SomeTest'` runs part of the suite. The whole suite takes a few minutes and
must be green before you open a pull request; the same build runs on GitHub for every pull request.

The tests check the Italian texts, whatever the language of your system. The interface tests also
save images in `build/snapshots`: they assert nothing, they are there for you to look at when you
change how something is drawn.

## How the code is written

Follow what is already around your change; the shape of the existing file is the style guide. In
short:

- Java 27, no FXML: the interface is built in Java, the colors and the spacings are in the CSS files,
  and every color comes from `theme.css`, which defines the light and the dark theme.
- Logic stays out of the interface classes, so it can be tested without opening a window.
- Comments and names are in English, and they say *why*, not what the line already says. Keep them
  rare and useful.
- Every text the user reads goes in both `messages_en.properties` and `messages_it.properties`, under
  the same key. A key missing from one of the two is a bug.
- Nothing that blocks — a connection, a file, a command — runs on the JavaFX thread.
- Secrets never reach a log, a `toString()` or an error message.

Each change comes with its tests: a unit test when the logic can be reached directly, a test on the
real interface when it cannot.

## Pull requests

- One change per pull request, with the commits already tidy: each commit should build and pass the
  tests on its own.
- Write commit messages in English, in the imperative ("Keep the connection when the pane moves"),
  with a body that explains the reason when it is not obvious. Look at `git log` for the tone.
- Say in the description what you tested by hand, especially for things the suite cannot reach: real
  servers, the drag of a real mouse, a desktop that is not GNOME.

## License

Tessera is released under the [Apache License 2.0](LICENSE). By sending a pull request you agree that
your contribution is released under the same license, and that you have the right to send it.
