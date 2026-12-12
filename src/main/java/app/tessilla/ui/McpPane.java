package app.tessilla.ui;

import app.tessilla.mcp.McpService;
import app.tessilla.mcp.McpSettings;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.function.BiPredicate;

import static app.tessilla.i18n.Texts.tr;
import static app.tessilla.ui.Forms.*;

/**
 * Lets assistants like Claude use Tessilla through the Model Context Protocol.
 */
public final class McpPane extends BorderPane implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(McpPane.class);

  private final McpService service;
  private final BiPredicate<String, String> confirmation;
  private final CheckBox enabled = new CheckBox(tr("mcpPane.enabled"));
  private final CheckBox confirm = new CheckBox(tr("mcpPane.confirm"));
  private final CheckBox otherServers = new CheckBox(tr("mcpPane.otherServers"));
  private final TextField port = new TextField();
  /**
   * An alias of Claude Code, or the full name of a model; empty for its own choice.
   */
  private final ComboBox<String> model = new ComboBox<>();
  private final ComboBox<String> effort = new ComboBox<>();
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
    otherServers.setId("mcp-other-servers");
    port.setId("mcp-port");
    port.setPrefColumnCount(6);
    model.setId("mcp-model");
    model.setEditable(true);
    model.getItems().setAll(McpSettings.MODELS);
    model.setPromptText(tr("mcpPane.modelDefault"));
    model.setPrefWidth(260);
    effort.setId("mcp-effort");
    effort.getItems().add("");
    effort.getItems().addAll(McpSettings.EFFORTS);
    effort.setConverter(new javafx.util.StringConverter<>() {
      @Override
      public String toString(String value) {
        return switch (value == null ? "" : value) {
          case "low" -> tr("mcpPane.effortLow");
          case "medium" -> tr("mcpPane.effortMedium");
          case "high" -> tr("mcpPane.effortHigh");
          case "xhigh" -> tr("mcpPane.effortXhigh");
          case "max" -> tr("mcpPane.effortMax");
          default -> tr("mcpPane.effortDefault");
        };
      }

      @Override
      public String fromString(String text) {
        return effort.getItems().stream().filter(value -> toString(value).equals(text)).findFirst().orElse("");
      }
    });
    effort.setPrefWidth(260);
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
    row(form, "", tr("mcpPane.otherServersHelp"), otherServers);
    row(form, tr("mcpPane.model"), tr("mcpPane.modelHelp"), model);
    row(form, tr("mcpPane.effort"), tr("mcpPane.effortHelp"), effort);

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
    otherServers.setSelected(settings.otherServers());
    port.setText(Integer.toString(settings.port()));
    model.setValue(settings.model());
    model.getEditor().setText(settings.model());
    effort.setValue(settings.effort());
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
      // An editable list keeps what is typed in its field until Enter: the field has it already.
      service.apply(new McpSettings(enabled.isSelected(), number, confirm.isSelected(),
          otherServers.isSelected(), current.token(), model.getEditor().getText(),
          effort.getValue() == null ? "" : effort.getValue()));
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

  /**
   * The server keeps running.
   */
  @Override
  public void close() {
    service.setOnChange(() -> {
    });
  }
}
