package app.tessilla.assistant;

import app.tessilla.plugin.api.Texts;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.util.Locale;
import java.util.Properties;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * The texts of the plugin. Tessilla gives them when the plugin starts; until then, as in the tests,
 * they are read from the JAR in the language of the system, as Tessilla does.
 */
final class Strings {

    private static volatile Texts texts = new Bundled(Locale.getDefault());

    private Strings() {
    }

    static void use(Texts given) {
        texts = given;
    }

    static String tr(String key, Object... values) {
        return texts.tr(key, values);
    }

    /** The files of the texts, with English for the languages they do not have. */
    private static final class Bundled implements Texts {

        private final Properties texts;

        Bundled(Locale locale) {
            texts = load("en", new Properties());
            if (!locale.getLanguage().equals("en")) {
                texts.putAll(load(locale.getLanguage(), new Properties()));
            }
        }

        private static Properties load(String language, Properties loaded) {
            var name = "/tessilla-plugin/assistant/messages_" + language + ".properties";
            try (var input = Strings.class.getResourceAsStream(name)) {
                if (input != null) {
                    loaded.load(new InputStreamReader(input, UTF_8));
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return loaded;
        }

        @Override
        public String tr(String key, Object... values) {
            var text = texts.getProperty(key);
            if (text == null) {
                return key;
            }
            for (int i = 0; i < values.length; i++) {
                text = text.replace("{" + i + "}", String.valueOf(values[i]));
            }
            return text;
        }
    }
}
