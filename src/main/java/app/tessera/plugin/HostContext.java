package app.tessera.plugin;

import app.tessera.plugin.Extensions.Page;
import app.tessera.plugin.Extensions.PluginCommand;
import app.tessera.plugin.api.AppWindow;
import app.tessera.plugin.api.AssistantServer;
import app.tessera.plugin.api.Commands;
import app.tessera.plugin.api.Dialogs;
import app.tessera.plugin.api.PluginContext;
import app.tessera.plugin.api.PluginInfo;
import app.tessera.plugin.api.PluginStore;
import app.tessera.plugin.api.Registration;
import app.tessera.plugin.api.Sessions;
import app.tessera.plugin.api.SettingsPages;
import app.tessera.plugin.api.Texts;
import app.tessera.plugin.api.Toolbar;
import app.tessera.plugin.api.Windows;
import app.tessera.settings.Command;
import app.tessera.settings.Shortcut;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * What one plugin receives from Tessera. It keeps what the plugin registers, to take it away if the
 * plugin fails while it starts.
 */
final class HostContext implements PluginContext {

    private final PluginInfo plugin;
    private final Extensions extensions;
    private final AppServices services;
    private final Texts texts;
    private final PluginStore store;
    private final List<Registration> registrations = new ArrayList<>();
    private boolean starting = true;

    HostContext(PluginInfo plugin, ClassLoader classes, Extensions extensions, AppServices services,
                PluginStore store) {
        this.plugin = plugin;
        this.extensions = extensions;
        this.services = services;
        this.texts = new PluginTexts(classes, plugin.id(), Locale.getDefault());
        this.store = store;
    }

    /** The plugin started: it cannot register anything more. */
    void started() {
        starting = false;
    }

    /** The plugin failed while it started: what it registered goes away. */
    void undo() {
        starting = false;
        registrations.reversed().forEach(Registration::close);
        registrations.clear();
    }

    @Override
    public PluginInfo plugin() {
        return plugin;
    }

    @Override
    public Texts texts() {
        return texts;
    }

    @Override
    public PluginStore store() {
        return store;
    }

    @Override
    public Commands commands() {
        return this::register;
    }

    @Override
    public Toolbar toolbar() {
        return (command, symbol) -> {
            Objects.requireNonNull(symbol);
            if (!(command instanceof Handle handle)) {
                throw new IllegalArgumentException("Not a command of Tessera: " + command);
            }
            checkStarting();
            extensions.addButton(handle.entry().command(), symbol);
            return remember(() -> extensions.removeButton(handle.entry().command()));
        };
    }

    @Override
    public Sessions sessions() {
        return (key, program) -> {
            Objects.requireNonNull(program);
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("A key cannot be empty");
            }
            checkStarting();
            extensions.addRestorer(key, program);
            return remember(() -> extensions.removeRestorer(key));
        };
    }

    @Override
    public SettingsPages settings() {
        return (title, page) -> {
            checkStarting();
            var added = new Page(Objects.requireNonNull(title), Objects.requireNonNull(page));
            extensions.add(added);
            return remember(() -> extensions.remove(added));
        };
    }

    @Override
    public Windows windows() {
        return services.windows();
    }

    @Override
    public Dialogs dialogs() {
        return services.dialogs();
    }

    @Override
    public AssistantServer assistants() {
        return services.assistants();
    }

    private Commands.Command register(String name, String label, String defaultShortcut,
                                      Consumer<AppWindow> action) {
        Objects.requireNonNull(action);
        checkStarting();
        var shortcut = defaultShortcut == null || defaultShortcut.isBlank() ? null : Shortcut.parse(defaultShortcut);
        var command = Command.register(plugin.id() + "." + name, label, shortcut);
        var entry = new PluginCommand(command, action);
        extensions.add(entry);
        var registration = remember(() -> {
            extensions.remove(entry);
            Command.unregister(command);
        });
        return new Handle(entry, registration);
    }

    private void checkStarting() {
        if (!starting) {
            throw new IllegalStateException("A plugin can register only while it starts");
        }
    }

    /** Kept, to be undone if the plugin fails; closing it twice does nothing. */
    private Registration remember(Runnable undo) {
        var registration = new Registration() {
            private boolean closed;

            @Override
            public void close() {
                if (!closed) {
                    closed = true;
                    undo.run();
                }
            }
        };
        registrations.add(registration);
        return registration;
    }

    private record Handle(PluginCommand entry, Registration registration) implements Commands.Command {

        @Override
        public String id() {
            return entry.command().name();
        }

        @Override
        public void close() {
            registration.close();
        }
    }
}
