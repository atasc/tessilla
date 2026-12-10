package app.tessilla.mcp;

import app.tessilla.plugin.api.AssistantServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.BindException;
import java.nio.file.Path;
import java.util.Optional;

import static app.tessilla.i18n.Texts.tr;

/** Starts and stops the server for assistants, as its settings say. Used on the JavaFX thread. */
public final class McpService implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(McpService.class);

    private final Path file;
    private final TessillaTools.Backend backend;
    private final String version;
    private final McpActivity activity;
    private volatile McpSettings settings;
    /** Only for the panel of Tessilla, so it changes at each start and is never saved. */
    private final String panelToken = McpSettings.newToken();
    /** Read by other threads, for {@link #running()}. */
    private volatile McpHttpServer server;
    private TessillaTools tools;
    private String problem = "";
    private Runnable onChange = () -> { };

    /** @param activity where what assistants do is recorded; it is kept when the server restarts */
    public McpService(Path file, McpActivity activity, TessillaTools.Backend backend, String version) {
        this.file = file;
        this.activity = activity;
        this.backend = backend;
        this.version = version;
    }

    public McpActivity activity() {
        return activity;
    }

    /** Reads the settings, and starts the server if it is enabled. */
    public void start() {
        try {
            settings = McpSettings.load(file);
        } catch (IOException e) {
            LOG.warn("Could not read the settings of the MCP server", e);
            settings = McpSettings.defaults();
            problem = e.getMessage();
            return;
        }
        restart();
    }

    public McpSettings settings() {
        return settings == null ? McpSettings.defaults() : settings;
    }

    /** Saves new settings and applies them at once. */
    public void apply(McpSettings changed) throws IOException {
        changed.save(file);
        settings = changed;
        restart();
    }

    /** The address of the running server. */
    public Optional<String> url() {
        return server == null ? Optional.empty() : Optional.of(server.url());
    }

    /** Where clients reach the server, while it runs. Can be called on any thread. */
    public Optional<AssistantServer.Server> running() {
        var current = server;
        return current == null ? Optional.empty() : Optional.of(new AssistantServer.Server(current.url(), settings.token(), panelToken, settings.otherServers()));
    }

    /** Why the server is not running although it is enabled, or an empty string. */
    public String problem() {
        return problem;
    }

    public void setOnChange(Runnable action) {
        onChange = action;
    }

    private void restart() {
        stop();
        problem = "";
        if (settings.enabled()) {
            tools = new TessillaTools(backend);
            try {
                server = McpHttpServer.start(settings.port(), settings.token(), panelToken,
                        new McpProtocol(tools.allTools(), version, TessillaTools.instructions(), activity));
            } catch (IOException | RuntimeException e) {
                LOG.warn("Could not start the MCP server", e);
                // Usually Tessilla itself, open twice: only the first one has the server.
                problem = e instanceof BindException ? tr("mcp.portInUse", settings.port())
                        : tr("mcp.notStarted", settings.port(), e.getMessage());
                tools.close();
                tools = null;
            }
        }
        onChange.run();
    }

    private void stop() {
        if (server != null) {
            server.close();
            server = null;
        }
        if (tools != null) {
            tools.close();
            tools = null;
        }
    }

    @Override
    public void close() {
        stop();
    }
}
