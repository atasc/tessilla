package app.tessera.plugin;

import app.tessera.plugin.api.PluginContext;
import app.tessera.plugin.api.PluginInfo;

/** What one plugin receives from Tessera. */
record HostContext(PluginInfo plugin) implements PluginContext {
}
