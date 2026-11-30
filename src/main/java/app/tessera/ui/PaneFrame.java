package app.tessera.ui;

import app.tessera.layout.PaneId;
import app.tessera.terminal.TerminalSession;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

/** A terminal with the header used to identify, drag and manage it. */
final class PaneFrame extends BorderPane {

    private static final PseudoClass ACTIVE = PseudoClass.getPseudoClass("active");

    private final PaneId paneId;
    private final TerminalSession.Factory factory;
    private final TerminalPane terminal;
    private final HBox header;
    private final Button menuButton = new Button("⋮");

    PaneFrame(PaneId paneId, TerminalSession.Factory factory, TerminalPane terminal) {
        this.paneId = paneId;
        this.factory = factory;
        this.terminal = terminal;

        var title = new Label();
        title.textProperty().bind(terminal.titleProperty().map(text -> text.isEmpty() ? "Terminale" : text));
        title.setMaxWidth(Double.MAX_VALUE);
        title.setMinWidth(0);
        HBox.setHgrow(title, Priority.ALWAYS);
        menuButton.setFocusTraversable(false);
        menuButton.setAccessibleText("Menu del pannello");
        header = new HBox(title, menuButton);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("pane-header");

        getStyleClass().add("pane-frame");
        setMinSize(0, 0);
        terminal.setMinSize(0, 0);
        setTop(header);
        setCenter(terminal);
    }

    PaneId paneId() {
        return paneId;
    }

    TerminalSession.Factory factory() {
        return factory;
    }

    TerminalPane terminal() {
        return terminal;
    }

    Node header() {
        return header;
    }

    Button menuButton() {
        return menuButton;
    }

    String title() {
        var title = terminal.titleProperty().get();
        return title.isEmpty() ? "Terminale" : title;
    }

    void setActive(boolean active) {
        pseudoClassStateChanged(ACTIVE, active);
    }
}
