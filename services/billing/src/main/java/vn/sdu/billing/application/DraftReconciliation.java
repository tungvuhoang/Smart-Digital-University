package vn.sdu.billing.application;

import java.util.UUID;
import vn.sdu.billing.adapters.persistence.BillingInboxRepository;
import vn.sdu.billing.adapters.persistence.BillingInboxRepository.FrozenFee;
import vn.sdu.billing.adapters.persistence.BillingInboxRepository.Registration;
import vn.sdu.billing.adapters.persistence.BillingInboxRepository.Term;
import vn.sdu.billing.adapters.persistence.DraftRepository;
import vn.sdu.billing.adapters.persistence.DraftRepository.Line;

public final class DraftReconciliation {
    private static final int CREDIT_LIMIT = 24;
    private static final long MAX_SAFE_VND = 9_007_199_254_740_991L;
    private final DraftRepository drafts;
    private final BillingInboxRepository enrollment;

    public DraftReconciliation(DraftRepository drafts, BillingInboxRepository enrollment) {
        this.drafts = drafts;
        this.enrollment = enrollment;
    }

    // Called after projection write while the inbox still holds the Billing term lock.
    public void reconcile(Term termState, Registration registration) {
        if (termState.snapshotStatus().equals("VERIFIED")) return;
        UUID term = registration.term();
        UUID student = registration.student();
        long projected = drafts.projectedCredits(term, student);
        if (projected > CREDIT_LIMIT) {
            drafts.markPending(term, student);
            return;
        }

        boolean pending = drafts.pending(term, student);
        var existing = drafts.lockInvoice(term, student);
        if (existing != null && !existing.status().equals("DRAFT")) return;
        if (existing == null && projected == 0) {
            if (pending) drafts.resolvePending(term, student);
            return;
        }

        var lifecycle = termState.lifecycle();
        var policy = enrollment.frozenFee(term);
        if (policy == null || !policy.id().equals(lifecycle.feePolicyId())
                || (existing != null && (!policy.id().equals(existing.policy()) || !lifecycle.dueAt().equals(existing.dueAt())))) {
            throw new IllegalStateException("Invalid frozen Billing invoice inputs");
        }
        boolean created = existing == null;
        UUID invoice = created ? drafts.createInvoice(term, student, policy.id(), lifecycle.dueAt()) : existing.id();
        if (pending || created) {
            rebuild(invoice, term, student, policy, pending);
        } else if (registration.status().equals("ACTIVE")) {
            insert(invoice, policy, new Line(registration.id(), registration.section(), registration.course(),
                    registration.code(), registration.credits()));
        } else if (!drafts.removeLine(invoice, registration.id())) {
            return;
        }

        int credits = 0;
        long total = 0;
        for (var line : drafts.amounts(invoice)) {
            credits = Math.addExact(credits, line.credits());
            total = Math.addExact(total, line.amount());
        }
        if (credits != projected || total > MAX_SAFE_VND) {
            throw new IllegalStateException("Billing draft totals disagree with projection");
        }
        drafts.totals(invoice, credits, total, created);
        if (pending) drafts.resolvePending(term, student);
    }

    private void rebuild(UUID invoice, UUID term, UUID student, FrozenFee policy, boolean pending) {
        if (pending) drafts.clearLines(invoice);
        for (var line : drafts.activeLines(term, student)) insert(invoice, policy, line);
    }

    private void insert(UUID invoice, FrozenFee policy, Line line) {
        long amount = Math.multiplyExact(line.credits(), policy.unitPrice());
        drafts.insertLine(invoice, policy.id(), line, policy.unitPrice(), amount);
    }
}
