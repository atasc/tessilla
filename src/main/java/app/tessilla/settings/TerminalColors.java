package app.tessilla.settings;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static app.tessilla.i18n.Texts.tr;

/**
 * A named color scheme of the terminals. Colors are written as {@code #rrggbb}.
 *
 * @param colors the 16 basic colors: eight normal ones, then the same ones brighter
 */
public record TerminalColors(String name, String foreground, String background, String cursor,
                             List<String> colors) {

    public static final int COLORS = 16;
    public static final int MAX_NAME = 80;
    private static final Pattern COLOR = Pattern.compile("#[0-9a-f]{6}");

    public TerminalColors {
        name = name.strip();
        if (name.isEmpty()) {
            throw new IllegalArgumentException(tr("terminalColors.nameMissing"));
        }
        if (name.length() > MAX_NAME || name.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.getType(c) == Character.FORMAT)) {
            throw new IllegalArgumentException(tr("terminalColors.nameInvalid"));
        }
        foreground = color(foreground);
        background = color(background);
        cursor = color(cursor);
        colors = colors.stream().map(TerminalColors::color).toList();
        if (colors.size() != COLORS) {
            throw new IllegalArgumentException(tr("terminalColors.count", COLORS));
        }
    }

    /** Whether the name is the same, as the user sees it. */
    public boolean hasName(String other) {
        return name.equalsIgnoreCase(other.strip());
    }

    private static String color(String text) {
        var lower = text.toLowerCase(Locale.ROOT);
        if (!COLOR.matcher(lower).matches()) {
            throw new IllegalArgumentException(tr("terminalColors.invalid", text));
        }
        return lower;
    }

    /** Every color, in the order of the constructor. */
    public Stream<String> all() {
        return Stream.concat(Stream.of(foreground, background, cursor), colors.stream());
    }
}
