package app.tessera.ui;

import app.tessera.mcp.McpService;
import app.tessera.mcp.McpSettings;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.function.BiPredicate;

import static app.tessera.i18n.Texts.tr;

/** Lets assistants like Claude use Tessera through the Model Context Protocol. */
public final class McpPane extends BorderPane implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(McpPane.class);

    private final McpService service;
    private final BiPredicate<String, String> confirmation;
    private final CheckBox enabled = new CheckBox(tr("mcpPane.enabled"));
    private final CheckBox confirm = new CheckBox(tr("mcpPane.confirm"));
    private final TextField port = new TextField();
    private final TextArea command = new TextArea();
    private final Label status = wrapped("");
    private final Label error = wrapped("");

    /**
     * @param confirmation asks the user a question, given the name of the action, and returns whether to go on
     * @param showActivity shows what assistants do
     */
    public McpPane(McpService service, BiPredicate<String, String> confirmation, Runnable showActivity) {
        this.service = service;
        this.confirmation = confirmation;
        enabled.setId("mcp-enabled");
        confirm.setId("mcp-confirm");
        port.setId("mcp-port");
        port.setPrefColumnCount(6);
        command.setId("mcp-command");
        command.setEditable(false);
        command.setWrapText(true);
        command.setPrefRowCount(4);

        var form = new GridPane();
        form.getStyleClass().add("form");
        var fields = new ColumnConstraints();
        fields.setHgrow(Priority.ALWAYS);
        form.getColumnConstraints().addAll(new ColumnConstraints(), fields);
        row(form, "", enabled);
        row(form, tr("mcpPane.port"), port);
        row(form, "", confirm);

        status.setId("mcp-status");
        error.setId("mcp-error");
        Messages.message(status, Messages.Kind.INFO);
        Messages.message(error, Messages.Kind.ERROR);
        var save = button(tr("common.save"), "mcp-save", this::save);
        var copy = button(tr("mcpPane.copy"), "mcp-copy", this::copy);
        var token = button(tr("mcpPane.newToken"), "mcp-new-token", this::newToken);
        var activity = button(tr("mcpPane.activity"), "mcp-activity-open", showActivity);
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var buttons = new HBox(8, token, activity, spacer, save);
        buttons.setAlignment(Pos.CENTER_LEFT);
        var title = new Label(tr("mcpPane.title"));
        title.getStyleClass().add("page-title");
        var commandTitle = new Label(tr("mcpPane.command"));
        commandTitle.setLabelFor(command);
        var content = new VBox(12, title, wrapped(tr("mcpPane.help")), form, buttons, status,
                commandTitle, command, new HBox(8, copy), wrapped(tr("mcpPane.warning")));
        content.getStyleClass().add("settings-content");
        var scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        getStyleClass().add("hosts-pane");
        getStylesheets().add(HostsPane.class.getResource("hosts.css").toExternalForm());
        setCenter(scroll);
        setBottom(error);

        service.setOnChange(this::showStatus);
        load(service.settings());
        showStatus();
    }

    private void load(McpSettings settings) {
        enabled.setSelected(settings.enabled());
        confirm.setSelected(settings.confirmConnections());
        port.setText(Integer.toString(settings.port()));
    }

    private void showStatus() {
        var settings = service.settings();
        var url = service.url();
        if (!service.problem().isEmpty()) {
            status.setText("");
            error.setText(service.problem());
        } else {
            error.setText("");
            status.setText(url.map(address -> tr("mcpPane.running", address)).orElse(tr("mcpPane.stopped")));
        }
        command.setText(settings.claudeCommand(url.orElse("http://127.0.0.1:" + settings.port() + "/mcp")));
    }

    private void save() {
        int number;
        try {
            number = Integer.parseInt(port.getText().strip());
        } catch (NumberFormatException _) {
            error.setText(tr("mcp.portRange", 1024, 65_535));
            return;
        }
        try {
            var current = service.settings();
            service.apply(new McpSettings(enabled.isSelected(), number, confirm.isSelected(), current.token()));
        } catch (IllegalArgumentException | IOException e) {
            LOG.warn("Could not save the settings of the MCP server", e);
            error.setText(e.getMessage());
        }
    }

    private void newToken() {
        if (!confirmation.test(tr("mcpPane.newTokenQuestion"), tr("mcpPane.newToken"))) {
            return;
        }
        try {
            service.apply(service.settings().withToken(McpSettings.newToken()));
        } catch (IOException e) {
            LOG.warn("Could not save the settings of the MCP server", e);
            error.setText(e.getMessage());
        }
    }

    private void copy() {
        var content = new ClipboardContent();
        content.putString(command.getText());
        Clipboard.getSystemClipboard().setContent(content);
        status.setText(tr("mcpPane.copied"));
    }

    /** The server keeps running. */
    @Override
    public void close() {
        service.setOnChange(() -> { });
    }

    private static void row(GridPane form, String text, Node field) {
        var label = new Label(text);
        label.setMinWidth(USE_PREF_SIZE);
        label.setLabelFor(field);
        form.addRow(form.getRowCount(), label, field);
    }

    private static Button button(String text, String id, Runnable action) {
        var button = new Button(text);
        button.setId(id);
        button.setMinWidth(USE_PREF_SIZE);
        button.setOnAction(_ -> action.run());
        return button;
    }

    private static Label wrapped(String text) {
        var label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(USE_PREF_SIZE);
        return label;
    }
}
