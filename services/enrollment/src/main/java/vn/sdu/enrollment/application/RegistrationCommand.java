package vn.sdu.enrollment.application;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.enrollment.adapters.messaging.EnrollmentCreatedOutbox;
import vn.sdu.enrollment.adapters.persistence.RegistrationJdbc;
import vn.sdu.enrollment.adapters.persistence.RegistrationRepository;
import vn.sdu.enrollment.application.RegistrationIdempotency.Execution;
import vn.sdu.enrollment.application.RegistrationIdempotency.Mutation;
import vn.sdu.enrollment.application.RegistrationIdempotency.Request;
import vn.sdu.enrollment.application.RegistrationIdempotency.Response;
import vn.sdu.enrollment.application.RegistrationValidation.Evidence;
import vn.sdu.enrollment.application.RegistrationValidation.Failure;
import vn.sdu.enrollment.application.RegistrationValidation.LockedSection;
import vn.sdu.enrollment.application.RegistrationValidation.Rejected;

import static vn.sdu.enrollment.application.RegistrationValidation.Failure.*;

@Service
public final class RegistrationCommand {
    private static final Logger LOG = LoggerFactory.getLogger(RegistrationCommand.class);
    private static final JsonMapper JSON = new JsonMapper();
    private final RegistrationIdempotency idempotency;
    private final RegistrationRepository repository;
    private final RegistrationDecision decision;
    private final EnrollmentCreatedOutbox outbox;
    private final TransactionTemplate rejectionAudit;
    private final MeterRegistry metrics;
    private final Counter accepted;
    private final Timer seatLockTime;

    public RegistrationCommand(RegistrationIdempotency idempotency, RegistrationRepository repository,
                               RegistrationDecision decision, EnrollmentCreatedOutbox outbox,
                               PlatformTransactionManager transactions, MeterRegistry metrics) {
        this.idempotency = idempotency;
        this.repository = repository;
        this.decision = decision;
        this.outbox = outbox;
        this.metrics = metrics;
        accepted = metrics.counter("sdu.enrollment.registration.accepted");
        seatLockTime = metrics.timer("sdu.enrollment.registration.seat.lock");
        rejectionAudit = new TransactionTemplate(transactions);
        rejectionAudit.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        rejectionAudit.setTimeout(1);
    }

    public Execution register(Request request, UUID section, UUID correlation, RegistrationDeadline deadline,
                              Supplier<Evidence> eligibility) {
        try {
            var completed = idempotency.execute(request, deadline, eligibility,
                    evidence -> apply(section, correlation, evidence), response ->
                            repository.audit(request.identity(), response.resourceId(), correlation, "SUCCESS", null),
                    decision::requireFresh, this::observeConflict);
            if (!completed.replay()) accepted.increment();
            return completed;
        } catch (Rejected rejection) {
            throw rejected(request, section, correlation, deadline, rejection.failure());
        } catch (DataAccessException | TransactionException databaseFailure) {
            var failure = mapDatabaseFailure(databaseFailure);
            if (failure == DEPENDENCY_UNAVAILABLE) logFailure(correlation, databaseFailure);
            throw rejected(request, section, correlation, deadline, failure);
        } catch (IllegalStateException invalidState) {
            logFailure(correlation, invalidState);
            throw rejected(request, section, correlation, deadline, INTERNAL_ERROR);
        }
    }

    private Mutation apply(UUID sectionId, UUID correlation, Evidence eligibility) {
        var section = repository.section(sectionId);
        var projectedTerm = section == null ? null : section.term();
        var expectedTerm = repository.expectedTerm(sectionId, projectedTerm);
        var term = expectedTerm == null ? null : repository.lockTerm(expectedTerm);
        var sectionTerm = section == null ? expectedTerm : projectedTerm;
        decision.requireResources(expectedTerm, sectionTerm, term != null, eligibility);
        if (section == null) decision.rejectIncomplete(eligibility, term.state(), SECTION_NOT_READY);
        if (!repository.hasSeatLedger(sectionId)) decision.rejectIncomplete(eligibility, term.state(), RESOURCE_INTEGRITY_BLOCKED);

        var student = eligibility.studentId();
        int credits = repository.lockCredits(student, expectedTerm);
        Supplier<Integer> lockSeats = () -> repository.lockSeats(sectionId);
        Integer seats = seatLockTime.record(lockSeats);
        if (seats == null) decision.rejectIncomplete(eligibility, term.state(), RESOURCE_INTEGRITY_BLOCKED);
        var pair = repository.lockPair(student, sectionId);
        if (pair != null && !repository.lockRegistration(pair.latest())) {
            decision.rejectIncomplete(eligibility, term.state(), RESOURCE_INTEGRITY_BLOCKED);
        }

        var facts = repository.facts(student, section);
        var slots = repository.slots(sectionId);
        var locked = new LockedSection(facts.manifestMatch() && !slots.isEmpty(), facts.duplicateSection(),
                facts.duplicateCourse(), slots, repository.activeSlots(student, expectedTerm), credits, section.credits(),
                seats < section.capacity());
        var at = decision.validateLocked(eligibility, term.state(), locked, facts.integrityBlocked());

        UUID registration = UUID.randomUUID();
        if (pair != null && pair.version() >= 9_007_199_254_740_991L) throw RESOURCE_INTEGRITY_BLOCKED.reject();
        long pairVersion = pair == null ? 1 : pair.version() + 1;
        repository.advancePair(student, sectionId, pair, registration, pairVersion, at);
        repository.insertRegistration(registration, section, eligibility, pairVersion, at);
        repository.incrementSeat(sectionId, at);
        repository.incrementCredits(student, expectedTerm, section.credits(), at);
        repository.markEnrolled(student, sectionId, at);
        outbox.append(registration, student, section, pairVersion, at, correlation);

        var body = JSON.createObjectNode();
        body.put("registrationId", registration.toString());
        body.put("studentId", student.toString());
        body.put("sectionId", sectionId.toString());
        body.put("termId", expectedTerm.toString());
        body.put("status", "ACTIVE");
        body.put("credits", section.credits());
        body.put("creditsInTerm", Math.addExact(credits, section.credits()));
        body.put("enrollmentPairVersion", pairVersion);
        body.put("externalSyncStatus", "PENDING");
        body.put("registeredAt", at.toInstant().toString());
        return new Mutation(new Response(registration, 201, body, Map.of("Content-Type", "application/json")), term.closeAt());
    }

    private Rejected rejected(Request request, UUID section, UUID correlation, RegistrationDeadline deadline,
                              Failure failure) {
        metrics.counter("sdu.enrollment.registration.rejected", "code", failure.name()).increment();
        if (failure.status() == 404 || failure.status() == 409 || failure.status() == 422
                || failure == RESOURCE_INTEGRITY_BLOCKED || failure == ELIGIBILITY_EXPIRED) {
            try {
                RegistrationJdbc.within(deadline, () -> rejectionAudit.execute(status -> {
                    repository.audit(request.identity(), section, correlation, "REJECTED", failure.name());
                    return null;
                }));
            } catch (DataAccessException | TransactionException | Rejected unavailable) {
                logFailure(correlation, unavailable);
            }
        }
        return failure.reject();
    }

    private void observeConflict(RuntimeException failure) {
        switch (sqlState(failure)) {
            case "55P03" -> metrics.counter("sdu.enrollment.database.lock.timeouts").increment();
            case "40P01" -> metrics.counter("sdu.enrollment.database.deadlocks").increment();
            case null, default -> {}
        }
    }

    static String sqlState(RuntimeException failure) {
        return NestedExceptionUtils.getMostSpecificCause(failure) instanceof SQLException sql ? sql.getSQLState() : null;
    }

    static Failure mapDatabaseFailure(RuntimeException failure) {
        if (!(NestedExceptionUtils.getMostSpecificCause(failure) instanceof SQLException sql) || sql.getSQLState() == null) {
            return DEPENDENCY_UNAVAILABLE;
        }
        return switch (sql.getSQLState()) {
            case "55P03", "57014", "40P01", "40001" -> CONCURRENT_UPDATE_RETRY;
            case "23505" -> {
                String message = sql.getMessage();
                if (message.contains("\"uq_reg_active_section\"")) yield ALREADY_ENROLLED;
                if (message.contains("\"uq_reg_active_course_term\"")) yield SUBJECT_DUPLICATE;
                yield DEPENDENCY_UNAVAILABLE;
            }
            default -> DEPENDENCY_UNAVAILABLE;
        };
    }

    static void logFailure(UUID correlation, RuntimeException failure) {
        var cause = NestedExceptionUtils.getMostSpecificCause(failure);
        String state = cause instanceof SQLException sql ? sql.getSQLState() : null;
        LOG.warn("Registration persistence failure correlationId={} failureType={} sqlState={}",
                correlation, cause.getClass().getSimpleName(), state);
    }
}
