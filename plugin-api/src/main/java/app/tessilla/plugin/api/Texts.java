package app.tessilla.plugin.api;

/**
 * The texts of a plugin, in the language of Tessilla. They are read from
 * {@code tessilla-plugin/<id>/messages_<language>.properties} in the JAR of the plugin, in UTF-8, with
 * {@code messages_en.properties} for the languages it does not have.
 */
public interface Texts {

    /**
     * @param values replace {0}, {1} and so on, as they are
     * @return the text, or the key if there is none
     */
    String tr(String key, Object... values);
}
