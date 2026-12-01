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
import javafx.util.Subscription;

import static app.tessera.i18n.Texts.tr;

/** A terminal with the header used to identify, drag and manage it. */
final class PaneFrame extends BorderPane {

    private static final PseudoClass ACTIVE = PseudoClass.getPseudoClass("active");

    private final PaneId paneId;
    private final TerminalSession.Factory factory;
    private final TerminalPane terminal;
    private final HBox header;
    private final Button menuButton = new Button("⋮");
    private final Label title = new Label();
    private final Subscription titleChanges;

    /** @param onTitleChange called when the title changes, until {@link #release} */
    PaneFrame(PaneId paneId, TerminalSession.Factory factory, TerminalPane terminal, Runnable onTitleChange) {
        this.paneId = paneId;
        this.factory = factory;
        this.terminal = terminal;

        titleChanges = terminal.titleProperty().subscribe((_, _) -> onTitleChange.run());
        title.textProperty().bind(terminal.titleProperty()
                .map(text -> text.isEmpty() ? tr("paneFrame.terminal") : text));
        title.setMaxWidth(Double.MAX_VALUE);
        title.setMinWidth(0);
        HBox.setHgrow(title, Priority.ALWAYS);
        menuButton.setFocusTraversable(false);
        menuButton.setAccessibleText(tr("paneFrame.menu"));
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

    /** Lets go of the terminal, so it can be shown elsewhere. The frame cannot be used any more. */
    void release() {
        titleChanges.unsubscribe();
        title.textProperty().unbind();
        setCenter(null);
    }

    String title() {
        var title = terminal.titleProperty().get();
        return title.isEmpty() ? tr("paneFrame.terminal") : title;
    }

    void setActive(boolean active) {
        pseudoClassStateChanged(ACTIVE, active);
    }
}
