package app.tessilla.ui;

import io.github.vlaaad.ghosttyfx.TerminalView;

/**
 * Reads the text of a terminal, scrollback included. GhosttyFX has no public method for this, so
 * tests use an internal one. It does not touch the clipboard. Not for application code.
 */
final class TerminalText {

    private TerminalText() {
    }

    static int count(TerminalView view, String text) throws ReflectiveOperationException {
        view.selectAll();
        var method = TerminalView.class.getDeclaredMethod("selectedText");
        method.setAccessible(true);
        var contents = (String) method.invoke(view);
        return contents == null ? 0 : contents.split(java.util.regex.Pattern.quote(text), -1).length - 1;
    }
}
