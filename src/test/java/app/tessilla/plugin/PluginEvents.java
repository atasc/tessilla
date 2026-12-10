package app.tessilla.plugin;

import java.util.ArrayList;
import java.util.List;

/**
 * Where the test plugins write what happens to them. They see this class through the class loader of
 * the tests, which is the parent of theirs, as Tessilla's is of real plugins.
 */
public final class PluginEvents {

    private static final List<String> EVENTS = new ArrayList<>();

    /** Where a test plugin can leave its context, to show what happens when it is used later. */
    public static volatile Object context;

    private PluginEvents() {
    }

    public static synchronized void add(String event) {
        EVENTS.add(event);
    }

    static synchronized List<String> takeAll() {
        var all = List.copyOf(EVENTS);
        EVENTS.clear();
        return all;
    }
}
