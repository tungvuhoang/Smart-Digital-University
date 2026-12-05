package vn.sdu.billing.application;

import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.billing.adapters.messaging.InvoiceIssuedOutbox;
import vn.sdu.billing.adapters.persistence.BillingInboxRepository;
import vn.sdu.billing.adapters.persistence.DraftRepository;
import vn.sdu.billing.adapters.persistence.DraftRepository.PricedLine;
import vn.sdu.billing.adapters.persistence.FinalizationRepository;
import vn.sdu.billing.adapters.persistence.FinalizationRepository.IssuanceRun;
import vn.sdu.billing.adapters.persistence.FinalizationRepository.Outcome;
import vn.sdu.billing.adapters.persistence.SnapshotRepository;
import vn.sdu.billing.domain.EnrollmentLifecycle;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "SDU_BILLING_ISSUANCE_ENABLED", havingValue = "true")
class InvoiceFinalizer {
    private static final System.Logger LOG = System.getLogger(InvoiceFinalizer.class.getName());
    private static final long MAX_SAFE_VND = 9_007_199_254_740_991L;
    private final TransactionTemplate transaction;
    private final BillingInboxRepository terms;
    private final FinalizationRepository runs;
    private final SnapshotRepository snapshots;
    private final DraftRepository drafts;
    private final InvoiceIssuedOutbox outbox;

    InvoiceFinalizer(DataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        terms = new BillingInboxRepository(jdbc);
        runs = new FinalizationRepository(jdbc);
        snapshots = new SnapshotRepository(jdbc);
        drafts = new DraftRepository(jdbc);
        outbox = new InvoiceIssuedOutbox(jdbc);
        transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Scheduled(fixedDelay = 500)
    void finalizeNextStudent() {
        IssuanceRun claim;
        try {
            claim = transaction.execute(status -> claim());
        } catch (DataAccessException | TransactionException failure) {
            LOG.log(System.Logger.Level.WARNING, "Billing could not claim issuance: {0}",
                    failure.getClass().getSimpleName());
            return;
        }
        if (claim == null) return;
        try {
            transaction.executeWithoutResult(status -> reconcileNext(claim));
        } catch (BillingFailure.Rejected rejection) {
            recordFailure(claim, rejection.code(), false);
        } catch (ArithmeticException invalidAmount) {
            recordFailure(claim, BillingFailure.SNAPSHOT_CONFLICT.name(), false);
        } catch (DataAccessException | TransactionException failure) {
            var code = failure instanceof PessimisticLockingFailureException
                    ? BillingFailure.CONCURRENT_UPDATE_RETRY : BillingFailure.DEPENDENCY_UNAVAILABLE;
            LOG.log(System.Logger.Level.WARNING, "Billing issuance transaction failed runId={0}, type={1}",
                    claim.id(), failure.getClass().getSimpleName());
            recordFailure(claim, code.name(), true);
        }
    }

    private IssuanceRun claim() {
        terms.limits();
        UUID termId = runs.nextIssuanceTerm();
        if (termId == null) return null;
        var lockedTerm = terms.lockTerm(termId);
        if (lockedTerm == null || !"VERIFIED".equals(lockedTerm.snapshotStatus())) return null;
        return runs.claimIssuance(termId, UUID.randomUUID());
    }

    private void reconcileNext(IssuanceRun run) {
        terms.limits();
        var lockedTerm = terms.lockTerm(run.term());
        if (!runs.locksCurrentIssuance(run)) return;
        var term = lockedTerm.lifecycle();
        if (!"VERIFIED".equals(lockedTerm.snapshotStatus()) || !"CLOSED".equals(term.status())
                || !run.closure().equals(term.closureId())) {
            throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
        }
        var policy = terms.frozenFee(term.termId());
        if (policy == null || !policy.id().equals(term.feePolicyId())) {
            throw BillingFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }

        UUID student = runs.lockPendingStudent(run.id());
        if (student == null) {
            if (!runs.requiredOutcomesComplete(run)) throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
            runs.completeIssuance(run);
            return;
        }
        reconcileStudent(run, term, student, policy);
        runs.releaseIssuance(run);
    }

    private void recordFailure(IssuanceRun run, String code, boolean retryable) {
        try {
            transaction.executeWithoutResult(status -> {
                terms.limits();
                terms.lockTerm(run.term());
                if (runs.locksCurrentIssuance(run)) runs.failIssuance(run, code, retryable);
            });
        } catch (DataAccessException | TransactionException failure) {
            LOG.log(System.Logger.Level.WARNING, "Billing could not record issuance failure runId={0}, code={1}",
                    run.id(), code);
        }
    }

    private void reconcileStudent(IssuanceRun run, EnrollmentLifecycle term, UUID student,
            BillingInboxRepository.FrozenFee policy) {
        var existing = drafts.lockInvoice(term.termId(), student);
        if (existing != null && (!"DRAFT".equals(existing.status())
                || !policy.id().equals(existing.policy()) || !term.dueAt().equals(existing.dueAt()))) {
            throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
        }
        var expected = snapshots.invoiceLines(run.closure(), student).stream()
                .map(line -> new PricedLine(line, policy.id(), policy.unitPrice(),
                        Math.multiplyExact(line.credits(), policy.unitPrice())))
                .toList();
        if (expected.isEmpty() && existing == null) {
            runs.recordStudentOutcome(run, student, null, Outcome.NO_INVOICE);
            runs.auditStudentOutcome(run, term.termId(), student, null, Outcome.NO_INVOICE);
            return;
        }

        int credits = 0;
        long amount = 0;
        for (var line : expected) {
            credits = Math.addExact(credits, line.line().credits());
            amount = Math.addExact(amount, line.amount());
        }
        if (credits > 24 || amount > MAX_SAFE_VND) {
            throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
        }

        UUID invoice = existing == null ? drafts.createInvoice(term.termId(), student, policy.id(), term.dueAt())
                : existing.id();
        if (!drafts.lockLines(invoice).equals(expected)) {
            drafts.clearLines(invoice);
            for (var line : expected) {
                drafts.insertLine(invoice, line.policy(), line.line(), line.unitPrice(), line.amount());
            }
            if (!drafts.lockLines(invoice).equals(expected)) {
                throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
            }
        }

        var transition = drafts.finalizeInvoice(invoice, run.closure(), credits, amount);
        var outcome = credits > 0 ? Outcome.ISSUED : Outcome.VOID;
        runs.recordStudentOutcome(run, student, invoice, outcome);
        if (outcome == Outcome.ISSUED) {
            outbox.enqueue(invoice, student, term, transition, credits, amount, run.id());
        }
        runs.auditStudentOutcome(run, term.termId(), student, invoice, outcome);
    }
}
