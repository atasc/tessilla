package app.tessilla.storage;

import org.slf4j.Logger;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/**
 * A small JSON file that holds the state of one part of Tessilla, such as the collapsed groups or
 * the folder used last. They all behave the same way, which is why they share this class:
 * <ul>
 *   <li>the state can be rebuilt by using Tessilla, so a file that cannot be read is <b>ignored</b>
 *       and the next save replaces it. Nothing is shown to the user, and the log says only which
 *       kind of failure it was, never what the file contained;</li>
 *   <li>a file larger than {@code maxBytes} is not even parsed: another program, or an older
 *       version, must not be able to make Tessilla read a huge file into memory;</li>
 *   <li>the first field is a version. A file written by a newer version is ignored rather than
 *       half understood;</li>
 *   <li>saving goes through {@link PrivateFile}, in one step and readable only by the user.</li>
 * </ul>
 * It is not for the files that the user would miss if they were thrown away, such as the hosts, the
 * settings or the vault: those tell the user when they cannot be read, and are never replaced by
 * accident. Use one instance on one thread only.
 *
 * @param <T> the record written to the file, whose first component is the version
 */
public final class JsonStateFile<T> {

    /**
     * The settings these files are read and written with. Unknown fields, a null where a number is
     * expected and anything after the first document are all refused, so that a file which is not
     * quite what Tessilla wrote is ignored instead of half understood.
     *
     * <p>It deliberately does not refuse a <b>missing</b> field: records gain components between
     * versions, and a field that is null is left out when saving, so a good file can lack one.
     */
    public static final JsonMapper JSON = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    /**
     * The same settings without the indentation, for a file written again and again rather than
     * read by a person: the journal of the transfers is rewritten at every step of every file.
     * Reading does not care which of the two wrote the file.
     */
    public static final JsonMapper COMPACT = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    /** Whether what was read can be used. It may throw, as reading it does. */
    @FunctionalInterface
    public interface Check<T> {

        /** @return false for a version or a contents that this version of Tessilla cannot use */
        boolean isUsable(T contents) throws IOException;
    }

    private final Path file;
    private final Class<T> type;
    private final long maxBytes;
    private final Logger log;
    private final String what;
    private boolean keepsDamaged;

    /**
     * @param file     where the state is kept, or null to keep it only while Tessilla runs
     * @param maxBytes a larger file is ignored without being parsed
     * @param log      the logger of the class that owns the state, so the log says where it comes from
     * @param what     names the state in the log, such as {@code "the collapsed groups"}
     */
    public JsonStateFile(Path file, Class<T> type, long maxBytes, Logger log, String what) {
        this.file = file;
        this.type = type;
        this.maxBytes = maxBytes;
        this.log = log;
        this.what = what;
    }

    /**
     * Also keeps a file that could not be read, beside it and ending in {@code .damaged}, for a
     * state the user chose by hand and would want back. The next save still replaces the original.
     */
    public JsonStateFile<T> keepingDamaged() {
        keepsDamaged = true;
        return this;
    }

    /** What the file holds, or empty if there is none or it cannot be used. Never throws. */
    public Optional<T> read(Check<T> usable) {
        if (file == null || !Files.exists(file)) {
            return Optional.empty();
        }
        try {
            if (Files.size(file) > maxBytes) {
                throw new IOException("File too large");
            }
            var contents = JSON.readValue(Files.readAllBytes(file), type);
            if (contents == null || !usable.isUsable(contents)) {
                throw new IOException("Unsupported version or contents");
            }
            return Optional.of(contents);
        } catch (IOException | JacksonException | IllegalArgumentException e) {
            log.warn("Ignoring {}: {}", what, e.getClass().getSimpleName());
            if (keepsDamaged) {
                keepDamaged();
            }
            return Optional.empty();
        }
    }

    /** Replaces the file. A failure is only logged: the state stays as it is until the next save. */
    public void write(T contents) {
        if (file == null) {
            return;
        }
        try {
            PrivateFile.replace(file, JSON.writeValueAsBytes(contents));
        } catch (IOException | JacksonException e) {
            log.warn("Could not save {}: {}", what, e.getClass().getSimpleName());
        }
    }

    /** Like {@link #write}, but the caller wants to know, and to say, that it did not work. */
    public void writeOrThrow(T contents) throws IOException {
        if (file != null) {
            PrivateFile.replace(file, JSON.writeValueAsBytes(contents));
        }
    }

    private void keepDamaged() {
        try {
            Files.copy(file, file.resolveSibling(file.getFileName() + ".damaged"),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            log.warn("Could not keep a copy of {}: {}", file.getFileName(), e.getClass().getSimpleName());
        }
    }
}
