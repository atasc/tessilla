package app.tessilla.ui;

import java.io.IOException;
import java.lang.ProcessBuilder.Redirect;
import java.util.List;

/** Starts a program of this computer, without waiting for it. */
@FunctionalInterface
public interface ProgramLauncher {

    /** Starts the real program. Its output is not read, so it can never fill a buffer and stop. */
    ProgramLauncher SYSTEM = command -> {
        var process = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(Redirect.DISCARD).start();
        process.getOutputStream().close();
    };

    void start(List<String> command) throws IOException;
}
