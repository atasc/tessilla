package app.tessilla.plugin;

import app.tessilla.plugin.api.AssistantServer;
import app.tessilla.plugin.api.Dialogs;
import app.tessilla.plugin.api.Windows;

/** What the application gives every plugin. */
public interface AppServices {

    Windows windows();

    Dialogs dialogs();

    AssistantServer assistants();

    /** For tests and for Tessilla started without windows. */
    AppServices NONE = new AppServices() {
        @Override
        public Windows windows() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Dialogs dialogs() {
            throw new UnsupportedOperationException();
        }

        @Override
        public AssistantServer assistants() {
            throw new UnsupportedOperationException();
        }
    };
}
