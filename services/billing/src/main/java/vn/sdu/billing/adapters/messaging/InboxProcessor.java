package vn.sdu.billing.adapters.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.springframework.amqp.core.Message;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.billing.adapters.http.EnrollmentAuthority;
import vn.sdu.billing.adapters.persistence.BillingInboxRepository;
import vn.sdu.billing.adapters.persistence.BillingInboxRepository.Registration;
import vn.sdu.billing.adapters.persistence.BillingInboxRepository.Term;
import vn.sdu.billing.adapters.persistence.SnapshotRepository;
import vn.sdu.billing.application.DraftReconciliation;
import vn.sdu.billing.domain.EnrollmentLifecycle;
import vn.sdu.billing.domain.FinalSnapshotPage.Row;

import static vn.sdu.billing.adapters.messaging.InboxEventValidator.QUEUE;

final class InboxProcessor {
    private final BillingInboxRepository repository;
    private final DraftReconciliation drafts;
    private final SnapshotRepository snapshots;
    private final EnrollmentAuthority authority;
    private final InboxEventValidator validator;
    private final TransactionTemplate transactions;
    private final Counter duplicates;
    private final Counter quarantines;

    InboxProcessor(BillingInboxRepository repository, DraftReconciliation drafts, SnapshotRepository snapshots,
                   EnrollmentAuthority authority, InboxEventValidator validator,
                   PlatformTransactionManager transactionManager, MeterRegistry metrics) {
        this.repository = repository;
        this.drafts = drafts;
        this.snapshots = snapshots;
        this.authority = authority;
        this.validator = validator;
        transactions = new TransactionTemplate(transactionManager);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        duplicates = metrics.counter("sdu.inbox.duplicates");
        quarantines = metrics.counter("sdu.inbox.quarantines");
    }

    void process(Message delivery) {
        String route = delivery.getMessageProperties().getReceivedRoutingKey();
        InboxEvent event;
        try {
            event = validator.read(delivery);
        } catch (InboxEventValidator.Invalid invalid) {
            quarantineAfterRollback(invalid.id, route, InboxEventValidator.hash(delivery.getBody()), invalid.getMessage());
            return;
        }
        try {
            Result result = transactions.execute(status -> apply(event, route, null));
            if (result == Result.NEEDS_AUTHORITY) {
                // The first transaction ended without an inbox receipt or projection write.
                var seed = authority.lifecycle(event.termId(), event.correlationId());
                result = transactions.execute(status -> apply(event, route, seed));
            }
            observe(result);
        } catch (RejectedSeed conflict) {
            quarantineAfterRollback(event.eventId(), route, event.envelopeHash(), conflict.getMessage());
        }
    }

    private Result apply(InboxEvent event, String route, EnrollmentLifecycle seed) {
        repository.limits();
        repository.lock("event", event.eventId());
        String receipt = repository.receipt(QUEUE, event.eventId());
        if (receipt != null) {
            return receipt.equals(event.envelopeHash()) ? Result.DUPLICATE : conflict(event, route, "EVENT_ID_CONFLICT");
        }

        Term term = repository.lockTerm(event.termId());
        boolean lifecycle = event.aggregateType().equals("EnrollmentTerm");
        boolean seeded = !lifecycle && term == null;
        if (seeded) {
            if (seed == null) return Result.NEEDS_AUTHORITY;
            if (!matchesPolicy(seed, null)) return conflict(event, route, "INVALID_FROZEN_FEE_POLICY");
            repository.putTerm(seed);
            term = new Term(seed, "NOT_LOADED");
        }
        if (!lifecycle) repository.lock("registration", event.aggregateId());
        String observed = repository.fingerprint(QUEUE, event);
        if (observed != null && !observed.equals(event.dataHash())) {
            if (seeded) throw new RejectedSeed("AGGREGATE_VERSION_CONFLICT");
            return conflict(event, route, "AGGREGATE_VERSION_CONFLICT");
        }
        return lifecycle ? applyLifecycle(event, route, term) : applyRegistration(event, route, term, seeded);
    }

    private Result applyLifecycle(InboxEvent event, String route, Term term) {
        var next = EnrollmentLifecycle.fromEvent(event.data());
        var current = term == null ? null : term.lifecycle();
        int ordering = Long.compare(next.version(), current == null ? 0 : current.version());
        if (ordering == 0 && !next.equals(current)) return conflict(event, route, "AGGREGATE_VERSION_CONFLICT");
        if (ordering > 0 && current != null && !current.canAdvanceTo(next)) {
            return conflict(event, route, "INVALID_LIFECYCLE_ADVANCE");
        }
        if (ordering >= 0 && !matchesPolicy(next, event.data().required("unitPriceVnd").asLong())) {
            return conflict(event, route, "INVALID_FROZEN_FEE_POLICY");
        }
        repository.receipt(QUEUE, event, outcome(ordering));
        if (ordering > 0) repository.putTerm(next);
        return Result.PROCESSED;
    }

    private Result applyRegistration(InboxEvent event, String route, Term term, boolean seeded) {
        Registration incoming = Registration.from(event);
        Registration previous = repository.lockRegistration(incoming.id());
        int ordering = Long.compare(event.version(), previous == null ? 0 : previous.version());
        if (previous != null && (!incoming.term().equals(previous.term()) || (ordering >= 0 && !incoming.sameResource(previous)))) {
            if (seeded) throw new RejectedSeed("REGISTRATION_STATE_CONFLICT");
            return conflict(event, route, "REGISTRATION_STATE_CONFLICT");
        }
        repository.receipt(QUEUE, event, outcome(ordering));
        if (ordering > 0) {
            repository.project(incoming, event.dataHash());
            if ("VERIFIED".equals(term.snapshotStatus())) {
                compareVerifiedSnapshot(event, term.lifecycle().closureId(), incoming);
            } else {
                drafts.reconcile(term, incoming);
            }
        }
        return Result.PROCESSED;
    }

    private void compareVerifiedSnapshot(InboxEvent event, UUID closure, Registration incoming) {
        var authoritative = snapshots.row(closure, incoming.id());
        if ("CANCELLED".equals(incoming.status())) {
            if (authoritative != null) {
                repository.snapshotDiscrepancy(event, closure, "CANCELLED_REGISTRATION_IN_SNAPSHOT");
            }
            return;
        }
        var projected = new Row(incoming.id(), incoming.student(), incoming.term(), incoming.section(),
                incoming.course(), incoming.code(), incoming.credits());
        if (!projected.equals(authoritative)) {
            repository.snapshotDiscrepancy(event, closure,
                    authoritative == null ? "ACTIVE_REGISTRATION_MISSING" : "ACTIVE_REGISTRATION_MISMATCH");
        }
    }

    private boolean matchesPolicy(EnrollmentLifecycle term, Long price) {
        var policy = repository.frozenFee(term.termId());
        if (policy == null) throw new IllegalStateException("Billing frozen fee policy unavailable");
        return term.feePolicyId().equals(policy.id()) && (price == null || price == policy.unitPrice());
    }

    private Result conflict(InboxEvent event, String route, String reason) {
        return quarantine(event.eventId(), route, event.envelopeHash(), reason);
    }

    private Result quarantine(UUID id, String route, String hash, String reason) {
        return repository.quarantine(QUEUE, id, route, hash, reason) == 1 ? Result.QUARANTINED : Result.PROCESSED;
    }

    private void quarantineAfterRollback(UUID id, String route, String hash, String reason) {
        var result = transactions.execute(status -> {
            repository.limits();
            return quarantine(id, route, hash, reason);
        });
        observe(result);
    }

    private void observe(Result result) {
        if (result == Result.DUPLICATE) duplicates.increment();
        if (result == Result.QUARANTINED) quarantines.increment();
    }

    private static String outcome(int order) {
        return order > 0 ? "APPLIED" : order == 0 ? "IGNORED_EQUAL" : "IGNORED_STALE";
    }

    private enum Result { NEEDS_AUTHORITY, PROCESSED, DUPLICATE, QUARANTINED }

    private static final class RejectedSeed extends RuntimeException {
        private RejectedSeed(String reason) {
            super(reason);
        }
    }
}
