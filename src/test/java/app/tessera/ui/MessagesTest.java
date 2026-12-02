package app.tessera.ui;

import app.tessera.settings.Theme;
import app.tessera.testing.Fx;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessagesTest {

    private final Themes themes = new Themes();
    private final List<Label> messages = new ArrayList<>();
    private VBox pane;
    private Stage stage;

    @BeforeAll
    static void startToolkit() throws Exception {
        Fx.start();
    }

    @BeforeEach
    void open() throws Exception {
        run(() -> {
            pane = new VBox(8);
            // The panes color their labels: the messages must keep their own colors.
            pane.getStyleClass().add("hosts-pane");
            pane.getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
            for (var kind : Messages.Kind.values()) {
                var message = Messages.message(new Label(), kind);
                message.setText("Messaggio " + kind.name().toLowerCase() + ": il backup è stato salvato in una "
                        + "cartella con un nome molto lungo, che deve andare a capo");
                messages.add(message);
                pane.getChildren().add(message);
            }
            stage = new Stage();
            stage.setTitle("Tessera UI test");
            stage.setScene(themes.install(new Scene(pane, 480, 420)));
            stage.show();
        });
    }

    @AfterEach
    void close() throws Exception {
        run(stage::close);
    }

    @Test
    void eachKindHasItsOwnColors() throws Exception {
        for (var theme : List.of(Theme.LIGHT, Theme.DARK)) {
            run(() -> themes.set(theme));
            Fx.save(Fx.snapshot(pane), "messages-" + theme);
            var texts = new ArrayList<Color>();
            var fills = new ArrayList<Object>();
            for (var message : messages) {
                texts.add(Fx.call(() -> (Color) message.getTextFill()));
                fills.add(Fx.call(() -> message.getBackground().getFills().getFirst().getFill()));
                assertTrue(Fx.call(() -> message.getGraphic() != null));
            }
            assertEquals(texts.size(), texts.stream().distinct().count(), theme + ": " + texts);
            assertEquals(fills.size(), fills.stream().distinct().count(), theme + ": " + fills);
            var surface = Fx.call(() -> pane.getBackground().getFills().getFirst().getFill());
            fills.forEach(fill -> assertNotEquals(surface, fill));
        }
    }

    @Test
    void anEmptyMessageTakesNoSpace() throws Exception {
        var message = messages.getFirst();
        run(() -> message.setText(""));
        assertFalse(Fx.call(message::isVisible));
        assertFalse(Fx.call(message::isManaged));
        run(() -> Messages.show(message, Messages.Kind.ERROR, "Non salvato"));
        assertTrue(Fx.call(message::isVisible));
        assertTrue(Fx.call(() -> message.getStyleClass().contains("message-error")));
        assertFalse(Fx.call(() -> message.getStyleClass().contains("message-success")));
        assertTrue(Fx.call(() -> ((Region) message.getParent()).getHeight() > 0));
    }

    private static void run(Runnable action) throws Exception {
        Fx.call(() -> {
            action.run();
            return null;
        });
    }
}
