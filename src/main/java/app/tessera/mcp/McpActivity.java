package app.tessera.mcp;

import app.tessera.files.OperationLog;
import app.tessera.files.OperationLog.Outcome;
import app.tessera.storage.UserDirectories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.StringJoiner;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * What assistants do with Tessera: each call of a tool, the clients that connect and the requests
 * that are refused. It is kept in memory, to be shown while it happens, and in a file readable only
 * by its owner, which can be followed with {@code tail -f}. The contents of files are never written,
 * only their length. Thread-safe.
 */
public final class McpActivity {

    private static final Logger LOG = LoggerFactory.getLogger(McpActivity.class);

    /** Arguments that hold the contents of files or other long texts. */
    private static final Set<String> CONTENTS = Set.of("content", "old_text", "new_text", "stdin");
    private static final int MAX_VALUE = 160;
    private static final int MAX_DETAIL = 400;
    static final long MAX_FILE_BYTES = 5L * 1024 * 1024;
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault());

    /** A call that has started. */
    public interface Call {

        void end(boolean failed, String result);
    }

    private final OperationLog log = new OperationLog();
    private final Path file;

    /** @param file where to write the activity too, or null to keep it only in memory */
    public McpActivity(Path file) {
        this.file = file;
    }

    public static Path defaultFile() {
        return UserDirectories.state().resolve("mcp-activity.log");
    }

    /** What is shown. */
    public OperationLog log() {
        return log;
    }

    public Path file() {
        return file;
    }

    /** Adds a call of a tool, which must be ended. */
    public Call start(String tool, JsonNode arguments) {
        var target = describe(arguments);
        var operation = log.start(tool, target);
        write("→ " + tool + (target.isEmpty() ? "" : " " + target));
        long started = System.nanoTime();
        return (failed, result) -> {
            var detail = shorten(oneLine(result), MAX_DETAIL);
            operation.end(failed ? Outcome.FAILED : Outcome.DONE, detail);
            long millis = (System.nanoTime() - started) / 1_000_000;
            write("← " + tool + (failed ? " FAILED " : " ok ") + millis + " ms"
                    + (detail.isEmpty() ? "" : ": " + detail));
        };
    }

    /** Adds something that happened at once. */
    public void note(String action, String target, boolean failed, String detail) {
        log.start(action, oneLine(target)).end(failed ? Outcome.FAILED : Outcome.DONE, oneLine(detail));
        write("• " + action + (target.isEmpty() ? "" : " " + oneLine(target))
                + (failed ? " FAILED" : "") + (detail.isEmpty() ? "" : ": " + oneLine(detail)));
    }

    /** The arguments on one line, without the contents of files. */
    public static String describe(JsonNode arguments) {
        if (!(arguments instanceof ObjectNode object)) {
            return "";
        }
        var text = new StringJoiner(" ");
        for (var name : object.propertyNames()) {
            var value = object.get(name);
            String shown;
            if (value.isString() && CONTENTS.contains(name)) {
                shown = "(" + value.asString().length() + " chars)";
            } else if (value.isString()) {
                shown = quote(shorten(value.asString(), MAX_VALUE));
            } else {
                shown = shorten(value.toString(), MAX_VALUE);
            }
            text.add(name + "=" + shown);
        }
        return text.toString();
    }

    private static String quote(String value) {
        return value.isEmpty() || value.chars().anyMatch(c -> c == ' ' || c == '"' || c == '\n' || c == '\t')
                ? '"' + oneLine(value).replace("\"", "\\\"") + '"'
                : value;
    }

    /** Line breaks would split the lines of the file, and are not shown in a table. */
    public static String oneLine(String text) {
        return text.strip().replace("\r\n", "\n").replace("\n", " ⏎ ").replace("\r", " ").replace("\t", " ");
    }

    private static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private synchronized void write(String line) {
        if (file == null) {
            return;
        }
        try {
            var directory = file.toAbsolutePath().getParent();
            Files.createDirectories(directory,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            if (Files.exists(file) && Files.size(file) > MAX_FILE_BYTES) {
                // One older file is kept, so the log never grows without limit.
                Files.move(file, file.resolveSibling(file.getFileName() + ".1"), StandardCopyOption.REPLACE_EXISTING);
            }
            if (!Files.exists(file)) {
                Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            }
            try (var channel = FileChannel.open(file, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                var bytes = ByteBuffer.wrap((TIME.format(Instant.now()) + " " + line + "\n").getBytes(UTF_8));
                while (bytes.hasRemaining()) {
                    channel.write(bytes);
                }
            }
        } catch (IOException e) {
            LOG.debug("Could not write the activity of the assistants", e);
        }
    }
}
