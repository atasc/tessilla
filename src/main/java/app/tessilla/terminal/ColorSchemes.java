package app.tessilla.terminal;

import app.tessilla.settings.TerminalColors;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The color schemes that come with Tessilla. They were converted from the ones of Tabby, which come
 * from iTerm2-Color-Schemes; the licenses are in {@code packaging/licenses/color-schemes}.
 */
public final class ColorSchemes {

    /** Used when the user chooses no scheme. */
    public static final TerminalColors TESSILLA_LIGHT = new TerminalColors("Tessilla chiaro",
            "#232a35", "#fafbfc", "#a86f0c", List.of(
            "#232a35", "#b4232f", "#2b7338", "#855600", "#1f5fb0", "#7c3fb0", "#0f6b70", "#5f6b7b",
            "#566173", "#c22f3c", "#2f7a3d", "#8f5d00", "#2a6cc4", "#8a4cc0", "#12747a", "#667284"));
    /** Used when the user chooses no scheme. */
    public static final TerminalColors TESSILLA_DARK = new TerminalColors("Tessilla scuro",
            "#d5dbe5", "#14181f", "#f0cb85", List.of(
            "#232a35", "#e5707a", "#7fc98f", "#e0b568", "#6ea8e8", "#b891e0", "#5fc4c0", "#c3cad6",
            "#566173", "#f28c95", "#9bdcaa", "#f0cb85", "#8fc0f5", "#ceadf0", "#82dad6", "#f2f5fa"));

    /** Read only when it is needed. */
    private static final class Community {

        private static final List<TerminalColors> SCHEMES = read();

        private static List<TerminalColors> read() {
            try (var file = ColorSchemes.class.getResourceAsStream("color-schemes.tsv")) {
                return new String(file.readAllBytes(), StandardCharsets.UTF_8).lines()
                        .map(line -> List.of(line.split("\t")))
                        .map(fields -> new TerminalColors(fields.get(0), fields.get(1), fields.get(2), fields.get(3),
                                fields.subList(4, fields.size())))
                        .toList();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private ColorSchemes() {
    }

    /** The schemes made by the community, sorted by name. */
    public static List<TerminalColors> community() {
        return Community.SCHEMES;
    }

    public static TerminalColors tessilla(boolean dark) {
        return dark ? TESSILLA_DARK : TESSILLA_LIGHT;
    }
}
