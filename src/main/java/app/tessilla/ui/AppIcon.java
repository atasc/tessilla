package app.tessilla.ui;

import javafx.scene.image.Image;
import javafx.stage.Stage;

import java.util.List;
import java.util.stream.IntStream;

/**
 * Icon of the application. JavaFX chooses among these sizes: on Linux with X11 it gave the desktop
 * only the one of 128 pixels, which the desktop then scales for title bars and task bars. The files
 * are made from {@code packaging/icons/tessilla-source.png} by {@code packaging/icons/render.sh}.
 */
public final class AppIcon {

    private static final List<Image> IMAGES = IntStream.of(16, 24, 32, 48, 64, 128, 256, 512)
            .mapToObj(AppIcon::load)
            .toList();

    private AppIcon() {
    }

    /** Dialogs take the icon of their owner, so they do not need this. */
    public static void apply(Stage window) {
        window.getIcons().setAll(IMAGES);
    }

    private static Image load(int size) {
        var name = "/app/tessilla/icons/tessilla-" + size + ".png";
        return new Image(AppIcon.class.getResource(name).toExternalForm());
    }
}
