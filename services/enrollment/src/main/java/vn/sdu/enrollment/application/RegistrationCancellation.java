package vn.sdu.enrollment.application;

import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.enrollment.adapters.messaging.EnrollmentCreatedOutbox;
import vn.sdu.enrollment.adapters.persistence.RegistrationRepository;
import vn.sdu.enrollment.adapters.persistence.RegistrationRepository.CancellationTarget;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository;
import vn.sdu.enrollment.application.RegistrationValidation.Rejected;

import static vn.sdu.enrollment.application.RegistrationValidation.Failure.*;

@Service
public final class RegistrationCancellation {
    private static final long MAX_PAIR_VERSION = 9_007_199_254_740_991L;
    private final RegistrationRepository registrations;
    private final TermOpenRepository database;
    private final EnrollmentCreatedOutbox outbox;
    private final TransactionTemplate transaction;

    public RegistrationCancellation(RegistrationRepository registrations, TermOpenRepository database,
                                    EnrollmentCreatedOutbox outbox, PlatformTransactionManager manager) {
        this.registrations = registrations;
        this.database = database;
        this.outbox = outbox;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void cancel(UUID registrationId, Actor actor, Supplier<UUID> identity) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Cancellation ownership must be checked before the transaction");
        }
        try {
            UUID student = identity.get();
            var target = registrations.cancellationTarget(registrationId, student);
            if (target == null) throw RESOURCE_NOT_FOUND.reject();
            transaction.executeWithoutResult(status -> apply(registrationId, actor, student, target));
        } catch (Rejected rejected) {
            if (rejected.failure() == RESOURCE_NOT_FOUND || rejected.failure().status() == 409
                    || rejected.failure() == RESOURCE_INTEGRITY_BLOCKED) {
                try {
                    transaction.executeWithoutResult(status -> {
                        database.boundWaits();
                        audit(registrationId, actor, "REJECTED", rejected.failure().name());
                    });
                } catch (DataAccessException | TransactionException unavailable) {
                    RegistrationCommand.logFailure(actor.correlation(), unavailable);
                }
            }
            throw rejected;
        } catch (DataAccessException | TransactionException unavailable) {
            RegistrationCommand.logFailure(actor.correlation(), unavailable);
            throw RegistrationCommand.mapDatabaseFailure(unavailable).reject();
        } catch (IllegalStateException invalidState) {
            RegistrationCommand.logFailure(actor.correlation(), invalidState);
            throw INTERNAL_ERROR.reject();
        }
    }

    private void apply(UUID registrationId, Actor actor, UUID student, CancellationTarget target) {
        database.boundWaits();
        var term = registrations.lockTerm(target.term());
        int credits = registrations.lockCredits(student, target.term());
        Integer seats = registrations.lockSeats(target.section());
        var pair = registrations.lockPair(student, target.section());
        var registration = registrations.lockForCancellation(registrationId, student);
        if (registration == null) throw RESOURCE_NOT_FOUND.reject();
        if ("CANCELLED".equals(registration.status())) return;

        var at = database.clock();
        var window = term.state();
        RegistrationValidation.requireOpen(window.status(), at.toInstant(), window.openAt(), window.closeAt());
        if (seats == null || seats < 1 || credits < registration.credits() || pair == null
                || !registrationId.equals(pair.latest()) || registration.pairVersion() != pair.version()
                || pair.version() >= MAX_PAIR_VERSION || registrations.cancellationBlocked(student, target)) {
            throw RESOURCE_INTEGRITY_BLOCKED.reject();
        }
        long pairVersion = Math.incrementExact(pair.version());
        registrations.cancel(registrationId, pairVersion, at);
        registrations.changeSeats(target.section(), -1, at);
        registrations.changeCredits(student, target.term(), -registration.credits(), at);
        registrations.markUnenrolled(student, target.section(), pairVersion, at);
        outbox.appendCancelled(registrationId, student, target, registration, pairVersion, at, actor.correlation());
        audit(registrationId, actor, "SUCCESS", null);
    }

    private void audit(UUID registrationId, Actor actor, String outcome, String reason) {
        registrations.audit(actor.issuer(), actor.subject(), "REGISTRATION_CANCEL", registrationId,
                actor.correlation(), outcome, reason);
    }

    public record Actor(String issuer, String subject, UUID correlation) {}
}
