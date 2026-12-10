package app.tessilla.i18n;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.util.Locale;
import java.util.Properties;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * The texts that the user sees, in the chosen language. They are in one file for each language, with
 * the same keys.
 *
 * <p>The language is chosen once, when Tessilla starts, so texts must never be kept in static fields:
 * those could be read before.
 */
public final class Texts {

    private static volatile Properties texts = load(Language.SYSTEM.locale());

    private Texts() {
    }

    /** Chooses the language, also for the texts of JavaFX and for numbers. */
    public static void use(Language language) {
        var locale = language.locale();
        texts = load(locale);
        Locale.setDefault(locale);
    }

    /**
     * Returns a text.
     *
     * @param values replace {0}, {1} and so on, as they are. Unlike in MessageFormat, apostrophes
     *               are not special and numbers have no separators
     */
    public static String tr(String key, Object... values) {
        var text = texts.getProperty(key);
        if (text == null) {
            // Better than an error that would hide the rest. The tests find the missing ones.
            return key;
        }
        return values.length == 0 ? text : fill(text, values);
    }

    /** Replaces {0}, {1} and so on in a text, like {@link #tr}: also for the texts of plugins. */
    public static String format(String text, Object... values) {
        return values.length == 0 ? text : fill(text, values);
    }

    /** In one pass, because a value can contain something like {1}. */
    private static String fill(String text, Object[] values) {
        var result = new StringBuilder();
        int from = 0;
        for (int open = text.indexOf('{'); open >= 0; open = text.indexOf('{', open + 1)) {
            if (open + 2 < text.length() && text.charAt(open + 2) == '}') {
                int index = text.charAt(open + 1) - '0';
                if (index >= 0 && index < values.length) {
                    result.append(text, from, open).append(values[index]);
                    from = open + 3;
                }
            }
        }
        return result.append(text.substring(from)).toString();
    }

    static Properties load(Locale locale) {
        var name = "messages_" + (locale.getLanguage().equals("it") ? "it" : "en") + ".properties";
        var loaded = new Properties();
        try (var reader = new InputStreamReader(Texts.class.getResourceAsStream(name), UTF_8)) {
            loaded.load(reader);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return loaded;
    }
}
