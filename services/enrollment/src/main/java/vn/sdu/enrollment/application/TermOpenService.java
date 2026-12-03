package vn.sdu.enrollment.application;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.enrollment.adapters.messaging.TermOpenedOutbox;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository.Term;

@Service
public final class TermOpenService {
    private static final Logger LOG = LoggerFactory.getLogger(TermOpenService.class);
    private final TermOpenRepository repository;
    private final TermOpenedOutbox outbox;
    private final TransactionTemplate transaction;

    public TermOpenService(TermOpenRepository repository, TermOpenedOutbox outbox, PlatformTransactionManager manager) {
        this.repository = repository;
        this.outbox = outbox;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Opened open(UUID id, Actor actor) {
        try {
            return transaction.execute(status -> apply(id, actor));
        } catch (Rejected rejection) {
            try {
                transaction.executeWithoutResult(status -> {
                    repository.boundWaits();
                    audit(id, actor, "REJECTED", rejection.code());
                });
            } catch (DataAccessException | TransactionException failure) {
                throw unavailable(actor, failure);
            }
            throw rejection;
        } catch (DataAccessException | TransactionException failure) {
            throw unavailable(actor, failure);
        }
    }

    private Opened apply(UUID id, Actor actor) {
        repository.boundWaits();
        var term = repository.lock(id).orElseThrow(() -> new Rejected(404, "RESOURCE_NOT_FOUND"));
        if ("CLOSED".equals(term.status())) throw new Rejected(409, "REGISTRATION_CLOSED");
        if ("OPEN".equals(term.status())) {
            audit(id, actor, "SUCCESS", null);
            return new Opened(term, term.version());
        }
        if (!"READY".equals(term.status())) throw new Rejected(409, "TERM_NOT_READY");
        var conditions = repository.preconditions(id);
        if (conditions.blocked()) throw new Rejected(503, "RESOURCE_INTEGRITY_BLOCKED");
        if (!conditions.complete()) throw new Rejected(409, "TERM_NOT_READY");

        var decision = repository.clock();
        verifyWindow(decision, term.openAt(), term.closeAt());
        if (term.version() >= 9_007_199_254_740_991L) throw new Rejected(503, "RESOURCE_INTEGRITY_BLOCKED");
        long version = term.version() + 1;
        repository.open(id, version, decision);
        outbox.append(term, version, decision, actor.correlation());
        audit(id, actor, "SUCCESS", null);
        return new Opened(term, version);
    }

    static void verifyWindow(OffsetDateTime decision, OffsetDateTime openAt, OffsetDateTime closeAt) {
        if (decision.isBefore(openAt)) throw new Rejected(409, "REGISTRATION_NOT_OPEN");
        if (!decision.isBefore(closeAt)) throw new Rejected(409, "REGISTRATION_CLOSED");
    }

    private void audit(UUID id, Actor actor, String outcome, String reason) {
        repository.audit(id, actor.issuer(), actor.subject(), actor.correlation(), outcome, reason);
    }

    private static Rejected unavailable(Actor actor, RuntimeException failure) {
        logPersistenceFailure("open", actor, failure);
        return new Rejected(503, "DEPENDENCY_UNAVAILABLE");
    }

    static void logPersistenceFailure(String action, Actor actor, RuntimeException failure) {
        var cause = NestedExceptionUtils.getMostSpecificCause(failure);
        String state = cause instanceof SQLException sql ? sql.getSQLState() : null;
        LOG.warn("Enrollment term {} unavailable correlationId={} failureType={} sqlState={}",
                action, actor.correlation(), cause.getClass().getSimpleName(), state);
    }

    public record Actor(String issuer, String subject, UUID correlation) {}

    public record Opened(Term term, long version) {}

    public static final class Rejected extends RuntimeException {
        private final int status;

        public Rejected(int status, String code) {
            super(code);
            this.status = status;
        }

        public int status() {
            return status;
        }

        public String code() {
            return getMessage();
        }
    }
}
