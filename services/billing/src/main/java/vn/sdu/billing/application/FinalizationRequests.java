package vn.sdu.billing.application;

import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.billing.adapters.http.EnrollmentAuthority;
import vn.sdu.billing.adapters.persistence.BillingInboxRepository;
import vn.sdu.billing.adapters.persistence.FeePolicyRepository;
import vn.sdu.billing.adapters.persistence.FinalizationRepository;
import vn.sdu.billing.adapters.persistence.FinalizationRepository.Run;
import vn.sdu.billing.application.FeePolicyCommands.Actor;
import vn.sdu.billing.domain.EnrollmentLifecycle;

public final class FinalizationRequests {
    private static final String ACTION = "FINALIZATION_REQUEST";
    private static final System.Logger LOG = System.getLogger(FinalizationRequests.class.getName());
    private final FinalizationRepository runs;
    private final BillingInboxRepository terms;
    private final FeePolicyRepository audits;
    private final TransactionTemplate transaction;

    public FinalizationRequests(FinalizationRepository runs, BillingInboxRepository terms,
            FeePolicyRepository audits, PlatformTransactionManager manager) {
        this.runs = runs;
        this.terms = terms;
        this.audits = audits;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Run request(UUID term, byte[] body, Actor actor, Supplier<EnrollmentAuthority> authority) {
        try {
            FeePolicyInputs.emptyObject(body);
            var enrollment = authority.get();
            if (enrollment == null) throw BillingFailure.DEPENDENCY_UNAVAILABLE.rejection();
            var closed = enrollment.finalizationLifecycle(term, actor.correlationId());
            if (!closed.status().equals("CLOSED")) throw BillingFailure.TERM_NOT_CLOSED.rejection();
            if (closed.count() > Integer.MAX_VALUE) throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
            return transaction.execute(status -> admit(closed, actor));
        } catch (BillingFailure.Rejected rejection) {
            try {
                transaction.executeWithoutResult(status -> {
                    terms.limits();
                    audit(actor, term, "REJECTED", rejection.code());
                });
            } catch (DataAccessException | TransactionException failure) {
                throw operationalFailure(actor.correlationId(), failure);
            }
            throw rejection;
        } catch (DataAccessException | TransactionException failure) {
            throw operationalFailure(actor.correlationId(), failure);
        }
    }

    public Run status(UUID term, UUID correlation) {
        try {
            var run = runs.find(term);
            if (run == null) throw BillingFailure.RESOURCE_NOT_FOUND.rejection();
            return run;
        } catch (DataAccessException failure) {
            throw operationalFailure(correlation, failure);
        }
    }

    private Run admit(EnrollmentLifecycle closed, Actor actor) {
        terms.limits();
        UUID term = closed.termId();
        var local = terms.lockTerm(term);
        var fee = terms.frozenFee(term);
        if (fee == null || !fee.id().equals(closed.feePolicyId())) {
            throw BillingFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }
        if (local != null) validateLocalClosure(local.lifecycle(), closed);
        var existing = runs.find(term);
        if (existing != null) {
            if (!existing.closureId().equals(closed.closureId())
                    || existing.expectedRegistrationCount() != closed.count()
                    || !existing.expectedSnapshotHash().equals(closed.snapshotHash())) {
                throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
            }
            return existing;
        }
        if (local == null || !local.lifecycle().status().equals("CLOSED")) terms.putTerm(closed);
        UUID run = UUID.randomUUID();
        if (!runs.insert(run, closed, actor.subject())) throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
        runs.pending(term);
        audit(actor, run, "SUCCESS", null);
        return runs.find(term);
    }

    private static void validateLocalClosure(EnrollmentLifecycle local, EnrollmentLifecycle closed) {
        if (!local.dueAt().equals(closed.dueAt()) || !local.feePolicyId().equals(closed.feePolicyId())) {
            throw BillingFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }
        boolean compatible = local.status().equals("CLOSED") ? local.equals(closed)
                : closed.version() > local.version() && local.canAdvanceTo(closed);
        if (!compatible) throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
    }

    private void audit(Actor actor, UUID resource, String outcome, String reason) {
        audits.audit(actor.issuer(), actor.subject(), ACTION, resource, actor.correlationId(), outcome, reason);
    }

    private static BillingFailure.Rejected operationalFailure(UUID correlation, RuntimeException failure) {
        var error = switch (failure) {
            case CannotCreateTransactionException ignored -> BillingFailure.DEPENDENCY_UNAVAILABLE;
            case DataAccessResourceFailureException ignored -> BillingFailure.DEPENDENCY_UNAVAILABLE;
            case PessimisticLockingFailureException ignored -> BillingFailure.CONCURRENT_UPDATE_RETRY;
            default -> BillingFailure.INTERNAL_ERROR;
        };
        LOG.log(System.Logger.Level.ERROR, "action={0} correlationId={1} code={2}", ACTION, correlation, error.name());
        return error.rejection();
    }
}
