package app.tessilla.testing;

import java.util.List;

/**
 * The only interactive shell that tests may start. Without the settings of the user, bash keeps
 * only 500 lines of history: it would shorten the real file, even if nothing is typed. An empty
 * HISTFILE makes it leave that file alone. {@code env} is replaced by the shell, so the process
 * number is that of the shell.
 */
public final class TestShell {

    public static final List<String> COMMAND =
            List.of("/usr/bin/env", "HISTFILE=", "/bin/bash", "--norc", "--noprofile", "-i");

    private TestShell() {
    }
}
