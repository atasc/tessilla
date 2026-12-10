package com.example.hello;

import app.tessilla.plugin.api.AppWindow;
import app.tessilla.plugin.api.PluginContext;
import app.tessilla.plugin.api.Texts;
import app.tessilla.plugin.api.TessillaPlugin;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

import java.util.HashMap;
import java.util.Map;

/**
 * Adds a command, with a shortcut and a button, that shows a panel beside the tabs, and a page of the
 * settings. Everything it registers is taken away by Tessilla when it stops.
 */
public final class HelloPlugin implements TessillaPlugin {

    /** One panel for each window, kept while it is hidden. */
    private final Map<AppWindow, Node> panels = new HashMap<>();
    private Texts texts;

    @Override
    public void start(PluginContext context) {
        texts = context.texts();
        // Saved as hello.toggle: the name must never change, or users lose the shortcut they chose.
        var toggle = context.commands().register("toggle", texts.tr("command.toggle"), "Ctrl+Alt+H",
                this::toggle);
        context.toolbar().add(toggle, "☺");
        context.settings().add(texts.tr("settings.title"), () -> page(texts.tr("settings.text")));
    }

    private void toggle(AppWindow window) {
        var panel = panels.get(window);
        if (panel != null && window.sidePanel().orElse(null) == panel) {
            window.setSidePanel(null);
            return;
        }
        if (panel == null) {
            panel = page(texts.tr("panel.greeting"));
            panels.put(window, panel);
            window.onClose(() -> panels.remove(window));
        }
        var terminal = window.focusedTitle()
                .map(title -> texts.tr("panel.terminal", title))
                .orElse(texts.tr("panel.noTerminal"));
        ((VBox) panel).getChildren().setAll(new Label(texts.tr("panel.greeting")), new Label(terminal));
        window.setSidePanel(panel);
    }

    private static VBox page(String text) {
        var page = new VBox(8, new Label(text));
        page.setPadding(new Insets(16));
        page.setPrefWidth(260);
        return page;
    }

    @Override
    public void stop() {
        panels.clear();
    }
}
