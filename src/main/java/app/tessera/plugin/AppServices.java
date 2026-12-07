package app.tessera.plugin;

import app.tessera.plugin.api.Dialogs;
import app.tessera.plugin.api.Windows;

/** What the application gives every plugin. */
public interface AppServices {

    Windows windows();

    Dialogs dialogs();

    /** For tests and for Tessera started without windows. */
    AppServices NONE = new AppServices() {
        @Override
        public Windows windows() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Dialogs dialogs() {
            throw new UnsupportedOperationException();
        }
    };
}
