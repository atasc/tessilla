package app.tessilla.plugin.api;

/**
 * A plugin, as described by its {@code META-INF/tessilla-plugin.properties}.
 *
 * @param id         unique, lowercase, for example {@code assistant}: it names the settings of the
 *                   plugin, so it must never change
 * @param name       what the user sees
 * @param version    of the plugin, chosen by its author
 * @param apiVersion of the API the plugin was compiled against, as {@code major.minor}
 * @param builtIn    whether it comes with Tessilla
 */
public record PluginInfo(String id, String name, String version, String apiVersion, boolean builtIn) {
}
