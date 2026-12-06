package vn.sdu.integration.application;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

public final class IntegrationRetry {
    public static final int MAX_ATTEMPTS = 6;
    private static final int[] DELAYS_SECONDS = {10, 30, 90, 300, 900};

    private IntegrationRetry() {}

    public static Duration delay(int completedAttempts, Duration floor) {
        return delay(completedAttempts, floor, ThreadLocalRandom.current().nextDouble(-0.1, 0.1));
    }

    public static Duration delay(int completedAttempts, Duration floor, double jitter) {
        if (completedAttempts < 1 || completedAttempts >= MAX_ATTEMPTS || jitter < -0.1 || jitter > 0.1) {
            throw new IllegalArgumentException("Invalid integration retry parameters");
        }
        var delay = Duration.ofMillis(Math.round(1000 * DELAYS_SECONDS[completedAttempts - 1] * (1 + jitter)));
        return floor.compareTo(delay) > 0 ? floor : delay;
    }
}
