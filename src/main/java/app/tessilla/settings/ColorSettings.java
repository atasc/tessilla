package app.tessilla.settings;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;

import static app.tessilla.i18n.Texts.tr;

/**
 * Colors of the terminals. The chosen schemes are whole copies, so they stay the same even if a
 * scheme of Tessilla, or one of the user, later changes.
 *
 * @param light    scheme for the light theme, or null for the one of Tessilla
 * @param dark     scheme for the dark theme, or null for the one of Tessilla
 * @param custom   schemes made by the user
 * @param generate whether the other 240 colors come from the basic ones
 * @param harmonious with a light scheme, whether the generated colors go from its background to its
 *                 text. Otherwise they go from dark to light, as programs expect
 */
public record ColorSettings(TerminalColors light, TerminalColors dark, List<TerminalColors> custom,
                            boolean generate, boolean harmonious) {

    public static final ColorSettings DEFAULT = new ColorSettings(null, null, List.of(), false, false);

    public ColorSettings {
        custom = List.copyOf(custom);
        var names = new HashSet<String>();
        if (!custom.stream().allMatch(scheme -> names.add(scheme.name().toLowerCase(Locale.ROOT)))) {
            throw new IllegalArgumentException(tr("colorSettings.repeated"));
        }
    }

    /** The scheme for a theme, or null for the one of Tessilla. */
    public TerminalColors scheme(boolean forDark) {
        return forDark ? dark : light;
    }

    public ColorSettings withScheme(boolean forDark, TerminalColors scheme) {
        return new ColorSettings(forDark ? light : scheme, forDark ? scheme : dark, custom, generate, harmonious);
    }

    /** Uses a scheme in both themes. */
    public ColorSettings withScheme(TerminalColors scheme) {
        return new ColorSettings(scheme, scheme, custom, generate, harmonious);
    }

    public ColorSettings withCustom(List<TerminalColors> schemes) {
        return new ColorSettings(light, dark, schemes, generate, harmonious);
    }

    public ColorSettings withPalette(boolean newGenerate, boolean newHarmonious) {
        return new ColorSettings(light, dark, custom, newGenerate, newHarmonious);
    }
}
