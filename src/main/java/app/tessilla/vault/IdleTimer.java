package app.tessilla.vault;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;

/**
 * Tells when the application has not been used for a while. It uses the time of day, which also
 * advances while the computer is suspended. Use on one thread only.
 */
public final class IdleTimer {

    private final InstantSource clock;
    private Duration limit;
    private Instant lastUse;

    public IdleTimer(Duration limit, InstantSource clock) {
        this.limit = limit;
        this.clock = clock;
        lastUse = clock.instant();
    }

    public void setLimit(Duration newLimit) {
        limit = newLimit;
    }

    /** Records that the user did something. */
    public void touch() {
        // After a long suspension, the first movement must not hide that the time had run out.
        if (!isExpired()) {
            lastUse = clock.instant();
        }
    }

    /** Starts counting again, for example after unlocking. */
    public void restart() {
        lastUse = clock.instant();
    }

    /** Also true if the clock was moved back, because the time spent is then unknown. */
    public boolean isExpired() {
        var elapsed = Duration.between(lastUse, clock.instant());
        return elapsed.isNegative() || elapsed.compareTo(limit) >= 0;
    }
}
