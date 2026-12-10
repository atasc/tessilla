package app.tessilla.ui;

import app.tessilla.plugin.PluginManager;
import app.tessilla.plugin.PluginStatus;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

import static app.tessilla.i18n.Texts.tr;
import static app.tessilla.ui.Forms.button;
import static app.tessilla.ui.Forms.spacer;
import static app.tessilla.ui.Forms.title;
import static app.tessilla.ui.Forms.wrapped;

/**
 * The plugins that Tessilla found when it started: turns them on and off, installs and removes them.
 * The changes take effect at the next start, so the list stays as it was at this one.
 */
public final class PluginsPane extends BorderPane {

    private static final Logger LOG = LoggerFactory.getLogger(PluginsPane.class);

    private final PluginManager manager;
    private final Supplier<Optional<Path>> chooser;
    private final BiPredicate<String, String> confirmation;
    private final Label status = Messages.message(new Label(), Messages.Kind.INFO);
    private final Label error = Messages.message(new Label(), Messages.Kind.ERROR);

    /**
     * @param manager      null if the list of the plugins turned off cannot be read: nothing can change
     * @param chooser      asks the user for a JAR
     * @param confirmation asks the user a question, given the name of the action, and returns whether to go on
     */
    public PluginsPane(List<PluginStatus> plugins, PluginManager manager, Supplier<Optional<Path>> chooser,
                       BiPredicate<String, String> confirmation) {
        this.manager = manager;
        this.chooser = chooser;
        this.confirmation = confirmation;
        status.setId("plugins-status");
        error.setId("plugins-error");

        var list = new VBox(10);
        list.setId("plugins-list");
        if (plugins.isEmpty()) {
            list.getChildren().add(wrapped(tr("pluginsPane.none")));
        }
        plugins.forEach(plugin -> list.getChildren().add(row(plugin)));
        var install = button(tr("pluginsPane.install"), "plugins-install", this::install);
        install.setDisable(manager == null);
        var content = new VBox(12, title(tr("pluginsPane.title")), wrapped(tr("pluginsPane.help")), list,
                new HBox(8, install), status, wrapped(tr("pluginsPane.warning")));
        if (plugins.stream().anyMatch(plugin -> plugin.state() == PluginStatus.State.SAFE_MODE)) {
            content.getChildren().add(2, Messages.message(new Label(tr("pluginsPane.safeMode")),
                    Messages.Kind.WARNING));
        }
        content.getStyleClass().add("settings-content");
        var scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        getStyleClass().add("hosts-pane");
        getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
        setCenter(scroll);
        setBottom(error);
        if (manager == null) {
            error.setText(tr("pluginsPane.unavailable"));
        }
    }

    private VBox row(PluginStatus plugin) {
        var id = plugin.id().replace('.', '_');
        var name = new Label(plugin.name());
        name.getStyleClass().add("plugin-name");
        var header = new HBox(8, name, new Label(plugin.version()), spacer());
        header.setAlignment(Pos.CENTER_LEFT);
        var state = new Label(state(plugin));
        state.setId("plugin-state-" + id);
        if (manager != null && PluginManager.switchable(plugin)) {
            var enabled = new CheckBox(tr("pluginsPane.enabled"));
            enabled.setId("plugin-enabled-" + id);
            enabled.setSelected(manager.enabled(plugin.id()));
            enabled.setOnAction(_ -> setEnabled(plugin, enabled));
            header.getChildren().add(enabled);
        }
        if (manager != null && manager.removable(plugin)) {
            var remove = new Button(tr("pluginsPane.remove"));
            remove.setId("plugin-remove-" + id);
            remove.setOnAction(_ -> remove(plugin, header, state));
            header.getChildren().add(remove);
        }
        var details = new Label(plugin.builtIn()
                ? tr("pluginsPane.builtIn", plugin.id())
                : tr("pluginsPane.external", plugin.id(), plugin.source()));
        details.setWrapText(true);
        details.setMinHeight(Label.USE_PREF_SIZE);
        var row = new VBox(4, header, state, details);
        if (!plugin.problem().isEmpty()) {
            var problem = Messages.message(new Label(plugin.problem()), Messages.Kind.ERROR);
            problem.setId("plugin-problem-" + id);
            row.getChildren().add(problem);
        }
        row.setId("plugin-" + id);
        return row;
    }

    private static String state(PluginStatus plugin) {
        return switch (plugin.state()) {
            case ACTIVE -> tr("pluginsPane.active");
            case DISABLED -> tr("pluginsPane.disabled");
            case SAFE_MODE -> tr("pluginsPane.notStartedSafeMode");
            case INCOMPATIBLE -> tr("pluginsPane.incompatible");
            case INVALID -> tr("pluginsPane.invalid");
            case DUPLICATE -> tr("pluginsPane.duplicate");
            case FAILED -> tr("pluginsPane.failed");
        };
    }

    private void setEnabled(PluginStatus plugin, CheckBox box) {
        error.setText("");
        try {
            manager.setEnabled(plugin.id(), box.isSelected());
            status.setText(tr("pluginsPane.restart"));
        } catch (IOException e) {
            LOG.warn("Could not save the plugins that are turned off", e);
            box.setSelected(!box.isSelected());
            error.setText(tr("pluginsPane.notSaved", e.getMessage()));
        }
    }

    private void remove(PluginStatus plugin, HBox header, Label state) {
        if (!confirmation.test(tr("pluginsPane.removeQuestion", plugin.name()), tr("pluginsPane.remove"))) {
            return;
        }
        error.setText("");
        try {
            manager.remove(plugin);
            header.getChildren().removeIf(node -> node instanceof CheckBox || node instanceof Button);
            state.setText(tr("pluginsPane.removed"));
            status.setText(tr("pluginsPane.restart"));
        } catch (IOException e) {
            LOG.warn("Could not remove the plugin {}", plugin.source(), e);
            error.setText(tr("pluginsPane.notRemoved", e.getMessage()));
        }
    }

    private void install() {
        var jar = chooser.get();
        if (jar.isEmpty()) {
            return;
        }
        error.setText("");
        var inspection = manager.inspect(jar.get());
        if (!inspection.installable()) {
            error.setText(tr("pluginsPane.notInstallable", jar.get().getFileName(), inspection.problem()));
            return;
        }
        var info = inspection.info();
        var question = manager.replaces(inspection)
                ? tr("pluginsPane.replaceQuestion", info.name(), info.version(), info.id())
                : tr("pluginsPane.installQuestion", info.name(), info.version(), info.id());
        if (!confirmation.test(question, tr("pluginsPane.installAction"))) {
            return;
        }
        try {
            manager.install(inspection);
            if (!manager.enabled(info.id())) {
                manager.setEnabled(info.id(), true);
            }
            status.setText(tr("pluginsPane.installed", info.name()));
        } catch (IOException e) {
            LOG.warn("Could not install the plugin {}", jar.get(), e);
            error.setText(tr("pluginsPane.notInstalled", e.getMessage()));
        }
    }
}
