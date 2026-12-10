package app.tessilla.ui;

import app.tessilla.testing.Fx;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.image.Image;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "DISPLAY", matches = ".+")
class AppIconTest {

    @Test
    void windowsAndTheirDialogsHaveEverySize() throws Exception {
        Fx.start();
        var stage = Fx.call(() -> {
            var window = new Stage();
            window.setTitle("Tessilla UI test");
            window.setScene(new Scene(new Pane(), 200, 100));
            AppIcon.apply(window);
            window.show();
            return window;
        });
        try {
            var icons = Fx.call(() -> List.copyOf(stage.getIcons()));
            assertEquals(List.of(16, 24, 32, 48, 64, 128, 256, 512),
                    icons.stream().map(icon -> (int) icon.getWidth()).toList());
            for (Image icon : icons) {
                assertFalse(icon.isError());
                assertEquals(icon.getWidth(), icon.getHeight());
                int last = (int) icon.getWidth() - 1;
                assertTrue(icon.getPixelReader().getColor(last, last).getOpacity() < 0.05, "opaque corner");
            }
            var dialogIcons = Fx.call(() -> {
                var alert = new Alert(Alert.AlertType.CONFIRMATION, "prova");
                alert.initOwner(stage);
                alert.show();
                var inherited = List.copyOf(((Stage) alert.getDialogPane().getScene().getWindow()).getIcons());
                alert.close();
                return inherited;
            });
            assertEquals(icons, dialogIcons);
        } finally {
            Fx.call(() -> {
                stage.close();
                return null;
            });
        }
    }
}
