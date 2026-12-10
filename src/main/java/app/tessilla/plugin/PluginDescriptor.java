package app.tessilla.plugin;

import app.tessilla.plugin.api.PluginApi;
import app.tessilla.plugin.api.PluginInfo;

import java.util.Properties;
import java.util.regex.Pattern;

import static app.tessilla.i18n.Texts.tr;

/** The contents of {@link PluginApi#DESCRIPTOR}: what the plugin is, and its class. */
record PluginDescriptor(PluginInfo info, String className) {

    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]*(\\.[a-z][a-z0-9-]*)*");
    private static final Pattern API = Pattern.compile("(\\d{1,4})\\.(\\d{1,4})");

    /** @throws IllegalArgumentException with the text for the user, if an entry is missing or wrong */
    static PluginDescriptor parse(Properties entries, boolean builtIn) {
        var id = required(entries, "id");
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException(tr("plugins.invalidId", id));
        }
        var api = required(entries, "api");
        if (!API.matcher(api).matches()) {
            throw new IllegalArgumentException(tr("plugins.invalidApi", api));
        }
        var name = entries.getProperty("name", "").strip();
        var info = new PluginInfo(id, name.isEmpty() ? id : name, required(entries, "version"), api, builtIn);
        return new PluginDescriptor(info, required(entries, "class"));
    }

    private static String required(Properties entries, String key) {
        var value = entries.getProperty(key, "").strip();
        if (value.isEmpty()) {
            throw new IllegalArgumentException(tr("plugins.missingEntry", key));
        }
        return value;
    }

    /**
     * Why this version of Tessilla cannot run the plugin, if it cannot: the major versions must be the
     * same, and the plugin must not need what a later minor version added.
     */
    String apiProblem() {
        var matcher = API.matcher(info.apiVersion());
        matcher.matches();
        int major = Integer.parseInt(matcher.group(1));
        int minor = Integer.parseInt(matcher.group(2));
        return major == PluginApi.MAJOR && minor <= PluginApi.MINOR
                ? ""
                : tr("plugins.apiMismatch", info.apiVersion(), PluginApi.VERSION);
    }
}
