package app.tessilla.plugin.api;

/**
 * What Tessilla gives a plugin. The registrations are only accepted during {@link TessillaPlugin#start};
 * if it throws, they are taken away.
 */
public interface PluginContext {

    /** The plugin itself, as its descriptor says. */
    PluginInfo plugin();

    Texts texts();

    PluginStore store();

    Commands commands();

    Toolbar toolbar();

    Sessions sessions();

    SettingsPages settings();

    Windows windows();

    Dialogs dialogs();

    AssistantServer assistants();
}
