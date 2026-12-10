package app.tessilla.plugin;

import app.tessilla.i18n.Texts;

import java.io.IOException;
import java.io.InputStreamReader;
import java.util.Locale;
import java.util.Properties;

import static java.nio.charset.StandardCharsets.UTF_8;

/** The texts of a plugin, see {@link app.tessilla.plugin.api.Texts}. */
final class PluginTexts implements app.tessilla.plugin.api.Texts {

    private final Properties texts;

    PluginTexts(ClassLoader classes, String id, Locale locale) {
        var folder = "tessilla-plugin/" + id + "/";
        var english = load(classes, folder + "messages_en.properties", new Properties());
        texts = load(classes, folder + "messages_" + locale.getLanguage() + ".properties", english);
    }

    @Override
    public String tr(String key, Object... values) {
        var text = texts.getProperty(key);
        return text == null ? key : Texts.format(text, values);
    }

    /** @param defaults what is missing from the file, or all of it when there is no file */
    private static Properties load(ClassLoader classes, String name, Properties defaults) {
        var loaded = new Properties(defaults);
        try (var input = classes.getResourceAsStream(name)) {
            if (input != null) {
                loaded.load(new InputStreamReader(input, UTF_8));
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read the texts " + name, e);
        }
        return loaded;
    }
}
