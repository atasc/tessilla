package app.tessilla.terminal;

import io.github.vlaaad.ghosttyfx.Terminal;

import java.io.OutputStream;

/**
 * A terminal that sits between another one and the screen, to change what passes through. Only
 * {@link #output()} is worth overriding: the input, the size and the closing belong to the terminal
 * underneath, and are passed straight to it.
 */
interface DelegatingTerminal extends Terminal {

    /** The terminal underneath. */
    Terminal terminal();

    @Override
    default OutputStream input() throws Exception {
        return terminal().input();
    }

    @Override
    @SuppressWarnings("deprecation")
    default void resize(int columns, int rows) throws Exception {
        terminal().resize(columns, rows);
    }

    @Override
    default void resize(int columns, int rows, int widthPx, int heightPx) throws Exception {
        terminal().resize(columns, rows, widthPx, heightPx);
    }

    @Override
    default void close() throws Exception {
        terminal().close();
    }
}
