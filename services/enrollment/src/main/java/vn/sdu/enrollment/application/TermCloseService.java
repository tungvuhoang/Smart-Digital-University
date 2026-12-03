package vn.sdu.enrollment.application;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.enrollment.adapters.messaging.TermOpenedOutbox;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository.Term;
import vn.sdu.enrollment.application.TermOpenService.Actor;
import vn.sdu.enrollment.application.TermOpenService.Rejected;

@Service
public final class TermCloseService {
    private final TermOpenRepository repository;
    private final TermOpenedOutbox outbox;
    private final TransactionTemplate transaction;

    public TermCloseService(TermOpenRepository repository, TermOpenedOutbox outbox, PlatformTransactionManager manager) {
        this.repository = repository;
        this.outbox = outbox;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Closed close(UUID id, Actor actor) {
        try {
            return transaction.execute(status -> apply(id, actor));
        } catch (Rejected rejected) {
            try {
                transaction.executeWithoutResult(status -> {
                    repository.boundWaits();
                    audit(id, actor, "REJECTED", rejected.code());
                });
            } catch (DataAccessException | TransactionException | IllegalStateException unavailable) {
                TermOpenService.logPersistenceFailure("close audit", actor, unavailable);
            }
            throw rejected;
        } catch (DataAccessException | TransactionException unavailable) {
            TermOpenService.logPersistenceFailure("close", actor, unavailable);
            var mapped = RegistrationCommand.mapDatabaseFailure(unavailable);
            if (mapped == RegistrationValidation.Failure.CONCURRENT_UPDATE_RETRY) {
                throw new Rejected(503, mapped.name());
            }
            throw new Rejected(503, "DEPENDENCY_UNAVAILABLE");
        } catch (IllegalStateException invalid) {
            TermOpenService.logPersistenceFailure("close", actor, invalid);
            throw new Rejected(500, "INTERNAL_ERROR");
        }
    }

    private Closed apply(UUID id, Actor actor) {
        repository.boundWaits();
        var term = repository.lock(id).orElseThrow(() -> new Rejected(404, "RESOURCE_NOT_FOUND"));
        // The exclusive term row lock waits for admitted registrations and cancellations to commit.
        var at = repository.clock();
        requireDue(at, term.closeAt());
        if ("CLOSED".equals(term.status())) {
            audit(id, actor, "SUCCESS", "ALREADY_CLOSED");
            return new Closed(term, term.version(), term.closureId(), term.registrationCount(), term.snapshotHash(), term.closedAt());
        }
        if (!"READY".equals(term.status()) && !"OPEN".equals(term.status())) throw new Rejected(409, "TERM_NOT_READY");
        if (repository.blocked(id) || term.readyAt() == null || term.version() >= 9_007_199_254_740_991L) {
            throw new Rejected(503, "RESOURCE_INTEGRITY_BLOCKED");
        }
        UUID closureId = UUID.randomUUID();
        var snapshot = repository.finalSnapshot(id);
        long version = Math.incrementExact(term.version());
        repository.close(id, version, closureId, snapshot, at);
        var closed = new Closed(term, version, closureId, snapshot.registrationCount(), snapshot.hash(), at);
        outbox.appendClosed(closed, actor.correlation());
        audit(id, actor, "SUCCESS", null);
        return closed;
    }

    static void requireDue(OffsetDateTime at, OffsetDateTime closeAt) {
        if (at.isBefore(closeAt)) throw new Rejected(409, "CLOSING_NOT_ALLOWED_YET");
    }

    private void audit(UUID id, Actor actor, String outcome, String reason) {
        repository.audit(id, actor.issuer(), actor.subject(), actor.correlation(), "TERM_CLOSE", outcome, reason);
    }

    public record Closed(Term term, long version, UUID closureId, int registrationCount, String snapshotHash,
                         OffsetDateTime closedAt) {}
}
