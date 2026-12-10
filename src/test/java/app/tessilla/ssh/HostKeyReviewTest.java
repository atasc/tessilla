package app.tessilla.ssh;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HostKeyReviewTest {

    private static final String KEY = "x9/tNRuteVzZeWJdS53grI+9Qw8/yNGD+rFFFPSsOhY";
    private static final String OTHER = "UrL0BaPmO01xN4w5eVGulmFWoCZ2Vhzw69jnFdU84HE";

    @ParameterizedTest
    @ValueSource(strings = {
            "SHA256:" + KEY, "  SHA256:" + KEY + "= ", KEY, KEY + "=",
            "256 SHA256:" + KEY + " root@server (ED25519)",
            // A field has one line, so the line breaks of a pasted text are lost.
            "256 SHA256:" + OTHER + " root@server (ECDSA)256 SHA256:" + KEY + " root@server (ED25519)"})
    void acceptsTheFingerprintAlsoInTheOutputOfSshKeygen(String typed) {
        assertTrue(HostKeyReview.matches(typed, "SHA256:" + KEY));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", " ", "=", "SHA256:", "x9/tNRu", "SHA256:" + OTHER, "sha256:" + KEY, "MD5:" + KEY,
            "SHA256:" + KEY + "A", "ASHA256:" + KEY, "SHA256: " + KEY, KEY + "==", "si", "256 " + KEY + " root@server",
            "SHA256:X9/tNRuteVzZeWJdS53grI+9Qw8/yNGD+rFFFPSsOhY", "SHA256:x9/tNRuteVzZeWJdS53grI+9Qw8/yNGD+rFFFPSsOh"})
    void refusesEverythingElse(String typed) {
        assertFalse(HostKeyReview.matches(typed, "SHA256:" + KEY));
    }

    @Test
    void showsTheCommandForTheTypeOfKey() {
        var start = "ssh-keygen -lf /etc/ssh/ssh_host_";
        assertEquals(start + "ed25519_key.pub", HostKeyReview.command("ssh-ed25519"));
        assertEquals(start + "ecdsa_key.pub", HostKeyReview.command("ecdsa-sha2-nistp256"));
        assertEquals(start + "rsa_key.pub", HostKeyReview.command("ssh-rsa"));
        assertEquals(start + "*_key.pub", HostKeyReview.command("new-type; rm -rf /"));
    }
}
