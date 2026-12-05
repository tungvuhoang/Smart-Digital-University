package vn.sdu.billing.application;

import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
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
        try {
            transaction.executeWithoutResult(status -> reconcileNext());
        } catch (DataAccessException | TransactionException failure) {
            LOG.log(System.Logger.Level.WARNING, "Billing issuance transaction failed: {0}",
                    failure.getClass().getSimpleName());
        }
    }

    private void reconcileNext() {
        terms.limits();
        UUID termId = runs.nextIssuanceTerm();
        if (termId == null) return;
        var lockedTerm = terms.lockTerm(termId);
        if (lockedTerm == null || !"VERIFIED".equals(lockedTerm.snapshotStatus())) return;
        var run = runs.lockIssuanceRun(termId);
        if (run == null) return;
        var term = lockedTerm.lifecycle();
        if (!"CLOSED".equals(term.status()) || !run.closure().equals(term.closureId())) {
            throw new IllegalStateException("Billing issuance closure disagrees with verified term input");
        }
        UUID student = runs.lockPendingStudent(run.id());
        if (student != null) reconcileStudent(run, term, student);
    }

    private void reconcileStudent(IssuanceRun run, EnrollmentLifecycle term, UUID student) {
        var existing = drafts.lockInvoice(term.termId(), student);
        var policy = terms.frozenFee(term.termId());
        if (policy == null || !policy.id().equals(term.feePolicyId())
                || (existing != null && (!"DRAFT".equals(existing.status())
                || !policy.id().equals(existing.policy()) || !term.dueAt().equals(existing.dueAt())))) {
            throw new IllegalStateException("Billing issuance does not have compatible frozen invoice inputs");
        }
        var expected = snapshots.invoiceLines(run.closure(), student).stream()
                .map(line -> new PricedLine(line, policy.id(), policy.unitPrice(),
                        Math.multiplyExact(line.credits(), policy.unitPrice())))
                .toList();
        if (expected.isEmpty() && existing == null) {
            runs.recordStudentOutcome(run, term.termId(), student, null, Outcome.NO_INVOICE);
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
            throw new IllegalStateException("Verified snapshot exceeds Billing invoice limits");
        }

        UUID invoice = existing == null ? drafts.createInvoice(term.termId(), student, policy.id(), term.dueAt())
                : existing.id();
        if (!drafts.lockLines(invoice).equals(expected)) {
            drafts.clearLines(invoice);
            for (var line : expected) {
                drafts.insertLine(invoice, line.policy(), line.line(), line.unitPrice(), line.amount());
            }
            if (!drafts.lockLines(invoice).equals(expected)) {
                throw new IllegalStateException("Reconciled invoice lines disagree with verified snapshot");
            }
        }

        var transition = drafts.finalizeInvoice(invoice, run.closure(), credits, amount);
        var outcome = credits > 0 ? Outcome.ISSUED : Outcome.VOID;
        runs.recordStudentOutcome(run, term.termId(), student, invoice, outcome);
        if (outcome == Outcome.ISSUED) {
            outbox.enqueue(invoice, student, term, transition, credits, amount, run.id());
        }
        runs.auditStudentOutcome(run, term.termId(), student, invoice, outcome);
    }
}
