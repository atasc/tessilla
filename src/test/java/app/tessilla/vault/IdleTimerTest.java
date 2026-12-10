package app.tessilla.vault;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdleTimerTest {

    private Instant now = Instant.parse("2026-11-30T10:00:00Z");
    private final IdleTimer timer = new IdleTimer(Duration.ofMinutes(15), () -> now);

    @Test
    void expiresOnlyWithoutActivity() {
        now = now.plusSeconds(14 * 60);
        timer.touch();
        now = now.plusSeconds(14 * 60);
        assertFalse(timer.isExpired());
        now = now.plusSeconds(60);
        assertTrue(timer.isExpired());
    }

    @Test
    void activityAfterASuspensionDoesNotPostponeTheLock() {
        now = now.plusSeconds(8 * 3600);
        timer.touch();
        assertTrue(timer.isExpired());
        timer.restart();
        assertFalse(timer.isExpired());
    }

    @Test
    void expiresWhenTheClockGoesBack() {
        now = now.minusSeconds(1);
        assertTrue(timer.isExpired());
    }
}
