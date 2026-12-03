package vn.sdu.enrollment.application;

import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import vn.sdu.enrollment.api.RegistrationCreate;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.enrollment.application.RegistrationValidation.*;

class EnrollmentValidationTest {
    private static final UUID TERM = UUID.randomUUID();
    private static final Instant OPEN = Instant.parse("2026-12-03T01:00:00Z");
    private static final Instant CLOSE = OPEN.plusSeconds(60);

    @Test
    void adjacent() {
        var candidates = List.of(slot(1, 9, 0, 10, 0));
        var active = List.of(slot(1, 8, 0, 9, 0), slot(2, 9, 0, 10, 0));
        assertDoesNotThrow(() -> requireNoScheduleConflict(candidates, active));
    }

    @Test
    void oneMinuteOverlap() {
        assertCode(Failure.SCHEDULE_CONFLICT, () -> requireNoScheduleConflict(
                List.of(slot(1, 9, 0, 10, 0)), List.of(slot(1, 9, 59, 11, 0))));
    }

    @Test
    void multiSlotOverlap() {
        assertCode(Failure.SCHEDULE_CONFLICT, () -> requireNoScheduleConflict(
                List.of(slot(1, 9, 0, 10, 0), slot(3, 10, 0, 11, 0)),
                List.of(slot(2, 9, 0, 10, 0), slot(3, 10, 30, 11, 30))));
    }

    @Test
    void creditLimit() {
        assertDoesNotThrow(() -> requireCredits(21, 3));
        assertCode(Failure.CREDIT_LIMIT_EXCEEDED, () -> requireCredits(22, 3));
    }

    @Test
    void unknownFieldsRejected() {
        var section = UUID.randomUUID();
        assertEquals(section, RegistrationCreate.parse("""
                {"sectionId":"%s"}
                """.formatted(section).getBytes(java.nio.charset.StandardCharsets.UTF_8)).sectionId());

        for (String body : List.of("""
                {"sectionId":"%s","studentId":"%s"}
                """.formatted(section, UUID.randomUUID()), """
                {"sectionId":"%s","sectionId":"%s"}
                """.formatted(section, section), """
                {"sectionId":"%s"}{}
                """.formatted(section), "{\"sectionId\":null}", "{}", "[]")) {
            assertCode(Failure.INVALID_REQUEST,
                    () -> RegistrationCreate.parse(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }
    }

    @Test
    void validatesKeySyntaxWithoutClaimingIt() {
        assertEquals("Case-sensitive.42", RegistrationCreate.requireKey(List.of("Case-sensitive.42")));
        assertCode(Failure.MISSING_IDEMPOTENCY_KEY, () -> RegistrationCreate.requireKey(null));
        assertCode(Failure.INVALID_REQUEST, () -> RegistrationCreate.requireKey(List.of("first", "second")));
        assertCode(Failure.INVALID_REQUEST, () -> RegistrationCreate.requireKey(List.of("a".repeat(129))));
    }

    @Test
    void snapshotBeforeManifest() {
        var evidence = new Evidence(UUID.randomUUID(), 2, OPEN, 0);
        assertCode(Failure.SECTION_NOT_READY,
                () -> requireResources(TERM, TERM, false, evidence, () -> OPEN.plusSeconds(5), () -> 5_000_000_000L));
    }

    @Test
    void unknownTermOrMismatchedSection() {
        var evidence = new Evidence(UUID.randomUUID(), 2, OPEN, 0);
        assertCode(Failure.RESOURCE_NOT_FOUND,
                () -> requireResources(TERM, null, false, evidence, () -> OPEN, () -> 0));
        assertCode(Failure.RESOURCE_NOT_FOUND,
                () -> requireResources(TERM, UUID.randomUUID(), true, evidence, () -> OPEN, () -> 0));
    }

    @Test
    void eligibilityTakesPrecedenceOverMissingResource() {
        var evidence = new Evidence(UUID.randomUUID(), 2, OPEN, 0);
        assertCode(Failure.ELIGIBILITY_EXPIRED, () -> requireResources(TERM, null, false, evidence,
                () -> OPEN.plusSeconds(5).plusNanos(1), () -> 0));
        assertCode(Failure.ELIGIBILITY_EXPIRED, () -> requireResources(TERM, TERM, false, evidence,
                () -> OPEN, () -> 5_000_000_001L));
        assertCode(Failure.ELIGIBILITY_EXPIRED,
                () -> requireResources(TERM, TERM, false, evidence, () -> OPEN.minusNanos(1), () -> 0));
    }

    @Test
    void failureReadingDatabaseTimeDoesNotBecomeMissingResource() {
        var databaseFailure = new DataAccessResourceFailureException("database unavailable");
        var evidence = new Evidence(UUID.randomUUID(), 2, OPEN, 0);
        assertSame(databaseFailure, assertThrows(DataAccessResourceFailureException.class,
                () -> requireResources(TERM, null, false, evidence, () -> { throw databaseFailure; }, () -> 0)));
    }

    @Test
    void registrationWindow() {
        assertCode(Failure.REGISTRATION_NOT_OPEN, () -> requireOpen("OPEN", OPEN.minusNanos(1), OPEN, CLOSE));
        assertCode(Failure.REGISTRATION_NOT_OPEN, () -> requireOpen("READY", OPEN, OPEN, CLOSE));
        assertDoesNotThrow(() -> requireOpen("OPEN", OPEN, OPEN, CLOSE));
        assertDoesNotThrow(() -> requireOpen("OPEN", CLOSE.minusNanos(1), OPEN, CLOSE));
        assertCode(Failure.REGISTRATION_CLOSED, () -> requireOpen("OPEN", CLOSE, OPEN, CLOSE));
        assertCode(Failure.REGISTRATION_CLOSED, () -> requireOpen("CLOSED", OPEN, OPEN, CLOSE));
    }

    @Test
    void errorPrecedenceForLockedFacts() {
        var evidence = new Evidence(UUID.randomUUID(), 2, OPEN, 0);
        var slots = List.of(slot(1, 9, 0, 10, 0));
        var term = new TermState("OPEN", OPEN, CLOSE);
        assertCode(Failure.ELIGIBILITY_EXPIRED, () -> validateLocked(evidence, OPEN.plusSeconds(6), 0, term,
                new LockedSection(false, true, true, slots, slots, 24, 3, false)));
        assertCode(Failure.SECTION_NOT_READY, () -> validateLocked(evidence, OPEN, 0, term,
                new LockedSection(false, true, true, slots, slots, 24, 3, false)));
        assertCode(Failure.ALREADY_ENROLLED, () -> validateLocked(evidence, OPEN, 0, term,
                new LockedSection(true, true, true, slots, slots, 24, 3, false)));
        assertCode(Failure.SUBJECT_DUPLICATE, () -> validateLocked(evidence, OPEN, 0, term,
                new LockedSection(true, false, true, slots, slots, 24, 3, false)));
        assertCode(Failure.SCHEDULE_CONFLICT, () -> validateLocked(evidence, OPEN, 0, term,
                new LockedSection(true, false, false, slots, slots, 24, 3, false)));
        assertCode(Failure.CREDIT_LIMIT_EXCEEDED, () -> validateLocked(evidence, OPEN, 0, term,
                new LockedSection(true, false, false, slots, List.of(), 24, 3, false)));
        assertCode(Failure.SECTION_FULL, () -> validateLocked(evidence, OPEN, 0, term,
                new LockedSection(true, false, false, slots, List.of(), 21, 3, false)));
    }

    private static Slot slot(int day, int startHour, int startMinute, int endHour, int endMinute) {
        return new Slot(day, LocalTime.of(startHour, startMinute), LocalTime.of(endHour, endMinute));
    }

    private static void assertCode(Failure code, org.junit.jupiter.api.function.Executable action) {
        assertEquals(code, assertThrows(Rejected.class, action).failure());
    }
}
