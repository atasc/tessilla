package app.tessera.plugin.api;

/** What Tessera gives a plugin. It grows with the needs of the plugins, see {@link PluginApi}. */
public interface PluginContext {

    /** The plugin itself, as its descriptor says. */
    PluginInfo plugin();
}
