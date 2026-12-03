package vn.sdu.enrollment.application;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

public final class RegistrationValidation {
    private static final Duration TTL = Duration.ofSeconds(5);

    private RegistrationValidation() {}

    // Resolve the section's term from the valid local projection or its manifest entry.
    // The term row and manifest arrive in one commit, so a known section with no term
    // row can only come from the projection. Only rejection samples the clock here.
    public static void requireResources(UUID expectedTerm, UUID sectionTerm, boolean termPresent, Evidence evidence,
                                        Supplier<Instant> databaseClock, LongSupplier monotonicClock) {
        boolean matchingSection = sectionTerm != null && sectionTerm.equals(expectedTerm);
        if (matchingSection && termPresent) return;

        requireFresh(evidence, databaseClock.get(), monotonicClock.getAsLong());
        throw (matchingSection ? Failure.SECTION_NOT_READY : Failure.RESOURCE_NOT_FOUND).reject();
    }

    // These facts must be read from Enrollment after acquiring the required write locks.
    // Active slots represent only ACTIVE registrations in the candidate section's term.
    public static void validateLocked(Evidence evidence, Instant decision, long decisionNanos,
                                      TermState term, LockedSection section) {
        validateLocked(evidence, decision, decisionNanos, term, section, false);
    }

    static void validateLocked(Evidence evidence, Instant decision, long decisionNanos, TermState term,
                               LockedSection section, boolean integrityBlocked) {
        requireFresh(evidence, decision, decisionNanos);
        requireOpen(term.status(), decision, term.openAt(), term.closeAt());
        if (!section.snapshotReady()) throw Failure.SECTION_NOT_READY.reject();
        if (integrityBlocked) throw Failure.RESOURCE_INTEGRITY_BLOCKED.reject();
        if (section.duplicateSection()) throw Failure.ALREADY_ENROLLED.reject();
        if (section.duplicateCourse()) throw Failure.SUBJECT_DUPLICATE.reject();
        requireNoScheduleConflict(section.slots(), section.activeTermSlots());
        requireCredits(section.activeCredits(), section.credits());
        if (!section.seatAvailable()) throw Failure.SECTION_FULL.reject();
    }

    public static void requireFresh(Evidence evidence, Instant decision, long decisionNanos) {
        long elapsed = decisionNanos - evidence.sampleStartedNanos();
        if (decision.isBefore(evidence.checkedAt()) || decision.isAfter(evidence.checkedAt().plus(TTL))
                || elapsed < 0 || elapsed > TTL.toNanos()) {
            throw Failure.ELIGIBILITY_EXPIRED.reject();
        }
    }

    static void requireOpen(String status, Instant decision, Instant openAt, Instant closeAt) {
        if ("CLOSED".equals(status) || !decision.isBefore(closeAt)) throw Failure.REGISTRATION_CLOSED.reject();
        if (!"OPEN".equals(status) || decision.isBefore(openAt)) throw Failure.REGISTRATION_NOT_OPEN.reject();
    }

    static void requireNoScheduleConflict(List<Slot> candidate, List<Slot> active) {
        for (Slot proposed : candidate) {
            for (Slot existing : active) {
                if (proposed.dayOfWeek() == existing.dayOfWeek() && proposed.start().isBefore(existing.end())
                        && existing.start().isBefore(proposed.end())) {
                    throw Failure.SCHEDULE_CONFLICT.reject();
                }
            }
        }
    }

    static void requireCredits(int active, int added) {
        if ((long) active + added > 24) throw Failure.CREDIT_LIMIT_EXCEEDED.reject();
    }

    public record Evidence(UUID studentId, long statusVersion, Instant checkedAt, long sampleStartedNanos) {}

    public record TermState(String status, Instant openAt, Instant closeAt) {}

    public record Slot(int dayOfWeek, LocalTime start, LocalTime end) {}

    public record LockedSection(boolean snapshotReady, boolean duplicateSection, boolean duplicateCourse,
                                List<Slot> slots, List<Slot> activeTermSlots, int activeCredits, int credits,
                                boolean seatAvailable) {}

    public enum Failure {
        INVALID_REQUEST(400), MISSING_IDEMPOTENCY_KEY(400), FORBIDDEN(403), RESOURCE_NOT_FOUND(404),
        SECTION_NOT_READY(409), REGISTRATION_NOT_OPEN(409), REGISTRATION_CLOSED(409), ALREADY_ENROLLED(409),
        SUBJECT_DUPLICATE(409), SCHEDULE_CONFLICT(409), CREDIT_LIMIT_EXCEEDED(409), SECTION_FULL(409),
        IDEMPOTENCY_KEY_REUSED(409), REQUEST_IN_PROGRESS(409), CONCURRENT_UPDATE_RETRY(503),
        STUDENT_INACTIVE(422), STUDENT_SERVICE_UNAVAILABLE(503), ELIGIBILITY_EXPIRED(503),
        DEPENDENCY_UNAVAILABLE(503), RESOURCE_INTEGRITY_BLOCKED(503), INTERNAL_ERROR(500);

        private final int status;

        Failure(int status) {
            this.status = status;
        }

        public int status() {
            return status;
        }

        public Rejected reject() {
            return reject(null);
        }

        public Rejected reject(Throwable cause) {
            return new Rejected(this, cause);
        }
    }

    public static final class Rejected extends RuntimeException {
        private final Failure failure;

        private Rejected(Failure failure, Throwable cause) {
            super(failure.name(), cause);
            this.failure = failure;
        }

        public Failure failure() {
            return failure;
        }
    }
}
