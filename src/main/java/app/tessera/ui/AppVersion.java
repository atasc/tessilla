package app.tessera.ui;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Properties;

/** The version of Tessera, which Gradle writes in the resources. */
public final class AppVersion {

    private AppVersion() {
    }

    public static String current() {
        var properties = new Properties();
        try (var resource = AppVersion.class.getResourceAsStream("/app/tessera/version.properties")) {
            properties.load(resource);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return properties.getProperty("version");
    }
}
