package app.tessilla.settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

import static app.tessilla.i18n.Texts.tr;

/**
 * How remote files are edited.
 *
 * @param editors    the editors in order of preference: a file opens with the first one whose mask matches
 *                   its name. The internal editor is always in the list, once.
 * @param wrapLines  whether the internal editor wraps long lines
 * @param tabSize    width of a tab in the internal editor, in characters
 * @param fontFamily font of the internal editor, or an empty string for the usual fixed-width one
 * @param fontSize   size of the font of the internal editor
 */
public record EditorSettings(List<Editor> editors, boolean wrapLines, int tabSize, String fontFamily,
                             int fontSize) {

    public static final int MIN_TAB_SIZE = 1;
    public static final int MAX_TAB_SIZE = 16;

    public static final EditorSettings DEFAULT = new EditorSettings(List.of(Editor.INTERNAL), false, 4, "", 14);

    /**
     * An editor.
     *
     * @param name    name shown in the menus; empty for the internal editor
     * @param command program and arguments, where {@code {file}} is the file to edit; without it the file is
     *                added at the end. Empty for the internal editor.
     * @param mask    names of the files it opens by default, such as {@code *.txt;*.sh}
     */
    public record Editor(String name, String command, String mask) {

        public static final Editor INTERNAL = new Editor("", "", "*");

        public Editor {
            name = name.strip();
            command = command.strip();
            mask = mask.strip();
            if (command.isEmpty() != name.isEmpty()) {
                throw new IllegalArgumentException(tr("editorSettings.nameAndCommand"));
            }
            if (mask.isEmpty()) {
                throw new IllegalArgumentException(tr("editorSettings.noMask"));
            }
            if (!command.isEmpty()) {
                // Fails if the quotes are not closed.
                arguments(command, "");
            }
        }

        public boolean internal() {
            return command.isEmpty();
        }

        /** The name for the user. */
        public String label() {
            return internal() ? tr("editorSettings.internal") : name;
        }

        /** Whether the mask matches the name of a file. Upper and lower case are the same. */
        public boolean matches(String fileName) {
            var lower = fileName.toLowerCase(Locale.ROOT);
            for (var part : mask.split(";")) {
                if (!part.isBlank() && glob(part.strip().toLowerCase(Locale.ROOT)).matcher(lower).matches()) {
                    return true;
                }
            }
            return false;
        }

        private static Pattern glob(String part) {
            var regex = new StringBuilder();
            for (var character : part.toCharArray()) {
                switch (character) {
                    case '*' -> regex.append(".*");
                    case '?' -> regex.append('.');
                    default -> regex.append(Pattern.quote(String.valueOf(character)));
                }
            }
            return Pattern.compile(regex.toString(), Pattern.DOTALL);
        }

        /** The program and its arguments for a file. Arguments in quotes can contain spaces. */
        public List<String> commandFor(String file) {
            return arguments(command, file);
        }
    }

    public EditorSettings {
        editors = List.copyOf(editors);
        Objects.requireNonNull(fontFamily);
        fontFamily = fontFamily.strip();
        if (editors.stream().filter(Editor::internal).count() != 1) {
            throw new IllegalArgumentException(tr("editorSettings.oneInternal"));
        }
        var names = new ArrayList<String>();
        for (var editor : editors) {
            var key = editor.label().toLowerCase(Locale.ROOT);
            if (names.contains(key)) {
                throw new IllegalArgumentException(tr("editorSettings.sameName", editor.label()));
            }
            names.add(key);
        }
        if (tabSize < MIN_TAB_SIZE || tabSize > MAX_TAB_SIZE) {
            throw new IllegalArgumentException(tr("editorSettings.tabRange", MIN_TAB_SIZE, MAX_TAB_SIZE));
        }
        if (fontSize < Settings.MIN_FONT_SIZE || fontSize > Settings.MAX_FONT_SIZE) {
            throw new IllegalArgumentException(
                    tr("settings.fontSizeRange", Settings.MIN_FONT_SIZE, Settings.MAX_FONT_SIZE));
        }
    }

    /** The editor that opens a file by default. */
    public Editor editorFor(String fileName) {
        return editors.stream().filter(editor -> editor.matches(fileName)).findFirst().orElse(Editor.INTERNAL);
    }

    /** The external editors, in order. */
    public List<Editor> external() {
        return editors.stream().filter(editor -> !editor.internal()).toList();
    }

    public EditorSettings withEditors(List<Editor> changed) {
        return new EditorSettings(changed, wrapLines, tabSize, fontFamily, fontSize);
    }

    /**
     * Splits a command line as a shell would for simple cases: spaces separate the arguments, and
     * single or double quotes keep them together. Nothing is expanded.
     */
    static List<String> arguments(String command, String file) {
        var result = new ArrayList<String>();
        var current = new StringBuilder();
        boolean started = false;
        boolean usedFile = false;
        char quote = 0;
        for (int i = 0; i < command.length(); i++) {
            char character = command.charAt(i);
            if (quote != 0) {
                if (character == quote) {
                    quote = 0;
                } else {
                    current.append(character);
                }
            } else if (character == '"' || character == '\'') {
                quote = character;
                started = true;
            } else if (Character.isWhitespace(character)) {
                if (started) {
                    usedFile |= add(result, current, file);
                    started = false;
                }
            } else {
                current.append(character);
                started = true;
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException(tr("editorSettings.openQuote"));
        }
        if (started) {
            usedFile |= add(result, current, file);
        }
        if (result.isEmpty()) {
            throw new IllegalArgumentException(tr("editorSettings.noProgram"));
        }
        if (!usedFile) {
            result.add(file);
        }
        return List.copyOf(result);
    }

    private static boolean add(List<String> result, StringBuilder current, String file) {
        var text = current.toString();
        current.setLength(0);
        boolean usesFile = text.contains("{file}");
        result.add(text.replace("{file}", file));
        return usesFile;
    }
}
