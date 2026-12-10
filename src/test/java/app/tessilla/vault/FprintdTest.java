package app.tessilla.vault;

import app.tessilla.vault.FingerprintReader.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** With small scripts in place of fprintd's programs: the real reader is never used. */
@Timeout(30)
class FprintdTest {

    @TempDir
    Path directory;

    @Test
    void readsTheFingersAndTheResults() throws Exception {
        var list = script("list", """
                echo "Using device /net/reactivated/Fprint/Device/0"
                echo "Fingerprints for user $1 on Digital Persona U.are.U 4000/4000B/4500 (press):"
                echo " - #0: right-index-finger"
                """);
        var match = script("match", """
                [ "$1" = anna ] || exit 3
                echo "Verify started!"
                echo "Verifying: right-index-finger"
                echo "Verify result: verify-match (done)"
                """);
        assertTrue(new Fprintd(list, match, "anna").ready());
        assertEquals(Result.MATCH, new Fprintd(list, match, "anna").verify());

        var noMatch = script("no-match", """
                echo "Verify result: verify-no-match (done)"
                exit 1
                """);
        assertEquals(Result.NO_MATCH, new Fprintd(list, noMatch, "anna").verify());
        var broken = script("broken", """
                echo "failed to claim device: Device was already claimed" >&2
                exit 1
                """);
        assertEquals(Result.UNAVAILABLE, new Fprintd(list, broken, "anna").verify());

        var none = script("none", """
                echo "User $1 has no fingers enrolled for Digital Persona U.are.U 4000/4000B/4500."
                """);
        assertFalse(new Fprintd(none, match, "anna").ready());
        var noDevice = script("no-device", "echo 'No devices available'; exit 1\n");
        assertFalse(new Fprintd(noDevice, match, "anna").ready());
        var missing = directory.resolve("missing");
        assertFalse(new Fprintd(missing, match, "anna").ready());
        assertEquals(Result.UNAVAILABLE, new Fprintd(list, missing, "anna").verify());
    }

    @Test
    void interruptingStopsTheWait() throws Exception {
        var started = directory.resolve("started");
        var waiting = script("waiting", "touch '" + started + "'\nexec sleep 60\n");
        var result = new AtomicReference<Object>();
        var thread = Thread.ofPlatform().start(() -> {
            try {
                result.set(new Fprintd(waiting, waiting, "anna").verify());
            } catch (InterruptedException e) {
                result.set(e);
            }
        });
        var deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!Files.exists(started) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(Files.exists(started));
        thread.interrupt();
        assertTrue(thread.join(Duration.ofSeconds(10)));
        assertTrue(result.get() instanceof InterruptedException, String.valueOf(result.get()));
    }

    private Path script(String name, String body) throws Exception {
        var file = directory.resolve(name);
        Files.writeString(file, "#!/bin/sh\n" + body);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }
}
