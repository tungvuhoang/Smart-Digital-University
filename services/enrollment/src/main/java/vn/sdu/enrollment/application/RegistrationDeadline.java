package vn.sdu.enrollment.application;

import java.time.Duration;

import static vn.sdu.enrollment.application.RegistrationValidation.Failure.CONCURRENT_UPDATE_RETRY;
import static vn.sdu.enrollment.application.RegistrationValidation.Failure.STUDENT_SERVICE_UNAVAILABLE;

public final class RegistrationDeadline {
    private static final long LIMIT_NANOS = Duration.ofSeconds(5).toNanos();
    private final long startedNanos;

    private RegistrationDeadline(long startedNanos) {
        this.startedNanos = startedNanos;
    }

    public static RegistrationDeadline start() {
        return new RegistrationDeadline(System.nanoTime());
    }

    public Duration remaining() {
        return Duration.ofNanos(Math.max(0, LIMIT_NANOS - (System.nanoTime() - startedNanos)));
    }

    public Duration studentTimeout() {
        Duration remaining = remaining();
        if (remaining.isZero()) throw STUDENT_SERVICE_UNAVAILABLE.reject();
        return remaining.compareTo(Duration.ofSeconds(2)) < 0 ? remaining : Duration.ofSeconds(2);
    }

    public long requireDatabaseMillis() {
        long remaining = remaining().toMillis();
        if (remaining <= 0) throw CONCURRENT_UPDATE_RETRY.reject();
        return remaining;
    }
}
