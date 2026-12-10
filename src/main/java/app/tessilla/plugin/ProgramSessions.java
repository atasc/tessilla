package app.tessilla.plugin;

import app.tessilla.plugin.api.Program;
import app.tessilla.terminal.LocalTerminal;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.terminal.UserPrompts;

import java.io.IOException;

import static app.tessilla.i18n.Texts.tr;

/** Terminals for the programs of plugins. */
public final class ProgramSessions {

    private ProgramSessions() {
    }

    /** Opens the program in a terminal of this computer. */
    public static TerminalSession.Factory of(Program program) {
        return new TerminalSession.Factory() {
            @Override
            public TerminalSession open(int columns, int rows, UserPrompts prompts) throws Exception {
                var terminal = LocalTerminal.open(program.command(), columns, rows);
                var onExit = program.onExit();
                terminal.ended().thenAccept(onExit::accept);
                return terminal;
            }

            @Override
            public String title() {
                return program.title();
            }

            @Override
            public String key() {
                return program.key();
            }

            @Override
            public String restartLabel() {
                var label = program.restartLabel();
                return label.isEmpty() ? TerminalSession.Factory.super.restartLabel() : label;
            }
        };
    }

    /**
     * Stands for a saved tab whose plugin is not loaded. It keeps the key, so that the tab is saved
     * again as it was and comes back with the plugin.
     */
    public static TerminalSession.Factory unavailable(String key) {
        return new TerminalSession.Factory() {
            @Override
            public TerminalSession open(int columns, int rows, UserPrompts prompts) throws IOException {
                throw new IOException(tr("plugins.sessionUnavailable"));
            }

            @Override
            public String key() {
                return key;
            }
        };
    }
}
