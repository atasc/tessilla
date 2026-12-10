package app.tessilla.vault;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Fingerprints through fprintd, the service most Linux distributions use for the readers. Tessilla
 * never sees the fingerprints: it only learns whether the finger is one the user enrolled, for
 * example with {@code fprintd-enroll}.
 */
public final class Fprintd implements FingerprintReader {

    private static final Logger LOG = LoggerFactory.getLogger(Fprintd.class);
    private static final Path LIST = Path.of("/usr/bin/fprintd-list");
    private static final Path VERIFY = Path.of("/usr/bin/fprintd-verify");
    private static final long LIST_SECONDS = 15;
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;

    private final Path list;
    private final Path verify;
    private final String user;

    public Fprintd() {
        this(LIST, VERIFY, System.getProperty("user.name"));
    }

    /** For tests, with other programs in place of fprintd's. */
    Fprintd(Path list, Path verify, String user) {
        this.list = list;
        this.verify = verify;
        this.user = user;
    }

    @Override
    public boolean ready() {
        if (!Files.isExecutable(list) || !Files.isExecutable(verify)) {
            return false;
        }
        try {
            var result = run(list, LIST_SECONDS);
            // " - #0: right-index-finger" for each finger.
            return result.output().lines().anyMatch(line -> line.strip().startsWith("- #"));
        } catch (IOException e) {
            LOG.warn("Could not list the fingerprints: {}", e.getClass().getSimpleName());
            return false;
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public Result verify() throws InterruptedException {
        if (!Files.isExecutable(verify)) {
            return Result.UNAVAILABLE;
        }
        try {
            var result = run(verify, 0);
            // "Verify result: verify-match (done)"; a wrong finger gives "verify-no-match".
            if (result.exitCode() == 0 && result.output().contains("verify-match")) {
                return Result.MATCH;
            }
            if (result.output().contains("verify-no-match")) {
                return Result.NO_MATCH;
            }
            LOG.warn("The fingerprint reader did not answer: exit code {}", result.exitCode());
            return Result.UNAVAILABLE;
        } catch (IOException e) {
            LOG.warn("Could not verify the fingerprint: {}", e.getClass().getSimpleName());
            return Result.UNAVAILABLE;
        }
    }

    private record Finished(int exitCode, String output) {
    }

    /** @param seconds 0 to wait until the program ends */
    private Finished run(Path program, long seconds) throws IOException, InterruptedException {
        var builder = new ProcessBuilder(List.of(program.toString(), user)).redirectErrorStream(true);
        builder.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
        // The results are the same in every language, but the other lines are not.
        builder.environment().put("LC_ALL", "C");
        var process = builder.start();
        var output = new ByteArrayOutputStream();
        var reader = Thread.ofVirtual().name("fprintd-output").start(() -> read(process.getInputStream(), output));
        try {
            if (seconds == 0) {
                process.waitFor();
            } else if (!process.waitFor(seconds, TimeUnit.SECONDS)) {
                throw new IOException("Timed out");
            }
            reader.join(TimeUnit.SECONDS.toMillis(5));
        } finally {
            if (process.isAlive()) {
                // fprintd frees the reader when the program that claimed it ends.
                process.descendants().forEach(ProcessHandle::destroy);
                process.destroy();
            }
        }
        synchronized (output) {
            return new Finished(process.exitValue(), output.toString(StandardCharsets.UTF_8));
        }
    }

    private static void read(InputStream input, ByteArrayOutputStream output) {
        var buffer = new byte[4096];
        try (input) {
            for (int read; (read = input.read(buffer)) >= 0; ) {
                synchronized (output) {
                    if (output.size() < MAX_OUTPUT_BYTES) {
                        output.write(buffer, 0, Math.min(read, MAX_OUTPUT_BYTES - output.size()));
                    }
                }
            }
        } catch (IOException _) {
            // The program ended or was stopped.
        }
    }
}
