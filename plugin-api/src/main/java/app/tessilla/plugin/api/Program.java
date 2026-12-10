package app.tessilla.plugin.api;

import java.util.List;
import java.util.function.IntConsumer;

/** A program that runs in a terminal of Tessilla, on this computer. */
public interface Program {

    /**
     * The program and its arguments. Called on a background thread each time the terminal starts,
     * also after a restart, so it may block. Its exception is shown in the terminal.
     */
    List<String> command() throws Exception;

    /** Shown until the program sets a title, or empty. */
    default String title() {
        return "";
    }

    /**
     * The key from which {@link Sessions} creates the program again after Tessilla restarts, or empty
     * if the tab must not come back.
     */
    default String key() {
        return "";
    }

    /** The name of the action that starts the program again after it ended, or empty for the usual one. */
    default String restartLabel() {
        return "";
    }

    /** Runs on a background thread when the program ends, with its exit code. */
    default IntConsumer onExit() {
        return code -> { };
    }
}
