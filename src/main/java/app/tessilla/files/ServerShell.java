package app.tessilla.files;

import java.io.IOException;
import java.util.List;

/**
 * Runs commands on the server, one at a time. Closing it, or losing the connection, also stops the
 * command that is running and lets it clean up.
 */
public interface ServerShell extends AutoCloseable {

    /** @param text what the command wrote, with its errors */
    record Output(String text, int status) {

        boolean succeeded() {
            return status == 0;
        }
    }

    /**
     * Waits for a script for {@code sh}. It must never contain names: they are passed as arguments, so
     * the shell cannot interpret them.
     */
    Output run(String script, List<String> arguments) throws IOException;

    /** Whether the file operations use the same kind of shell, so every path means the same file. */
    boolean sharesPaths();

    @Override
    void close() throws IOException;
}
