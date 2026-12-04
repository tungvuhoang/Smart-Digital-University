package vn.sdu.billing.application;

import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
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
import vn.sdu.billing.adapters.http.EnrollmentAuthority;
import vn.sdu.billing.adapters.persistence.BillingInboxRepository;
import vn.sdu.billing.adapters.persistence.FinalizationRepository;
import vn.sdu.billing.adapters.persistence.FinalizationRepository.Claim;
import vn.sdu.billing.adapters.persistence.SnapshotRepository;
import vn.sdu.billing.domain.FinalSnapshotPage;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "SDU_BILLING_FINALIZATION_WORKER_ENABLED", havingValue = "true", matchIfMissing = true)
class SnapshotLoader {
    private static final System.Logger LOG = System.getLogger(SnapshotLoader.class.getName());
    private final ObjectProvider<EnrollmentAuthority> authority;
    private final TransactionTemplate transaction;
    private final BillingInboxRepository terms;
    private final FinalizationRepository runs;
    private final SnapshotRepository snapshots;

    SnapshotLoader(DataSource dataSource, ObjectProvider<EnrollmentAuthority> authority) {
        this.authority = authority;
        transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var jdbc = new JdbcTemplate(dataSource);
        terms = new BillingInboxRepository(jdbc);
        runs = new FinalizationRepository(jdbc);
        snapshots = new SnapshotRepository(jdbc);
    }

    @Scheduled(fixedDelay = 1000)
    void loadNextPage() {
        var enrollment = authority.getIfAvailable();
        if (enrollment == null) return;
        Claim claim;
        try {
            claim = transaction.execute(status -> claim());
        } catch (DataAccessException | TransactionException unavailable) {
            LOG.log(System.Logger.Level.WARNING, "Billing could not claim a finalization run: {0}",
                    unavailable.getClass().getSimpleName());
            return;
        }
        if (claim == null) return;
        try {
            var page = enrollment.snapshot(claim.termId(), claim.closureId(), claim.cursor(), claim.token());
            transaction.executeWithoutResult(status -> apply(claim, page));
        } catch (BillingFailure.Rejected rejected) {
            recordFailure(claim, rejected.code(), rejected.status() == 503);
        } catch (DataAccessException | TransactionException unavailable) {
            LOG.log(System.Logger.Level.WARNING, "Billing snapshot persistence failure runId={0}, type={1}",
                    claim.runId(), unavailable.getClass().getSimpleName());
            recordFailure(claim, BillingFailure.DEPENDENCY_UNAVAILABLE.name(), true);
        }
    }

    private Claim claim() {
        terms.limits();
        UUID term = runs.nextTerm();
        if (term == null) return null;
        var locked = terms.lockTerm(term);
        if (locked == null || "VERIFIED".equals(locked.snapshotStatus())) return null;
        var claim = runs.claim(term, UUID.randomUUID());
        if (claim != null) runs.loading(term);
        return claim;
    }

    private void apply(Claim claim, FinalSnapshotPage page) {
        terms.limits();
        var locked = terms.lockTerm(claim.termId());
        if (!runs.locksCurrentClaim(claim)) return;
        if (locked == null || !locked.lifecycle().status().equals("CLOSED")
                || !claim.closureId().equals(locked.lifecycle().closureId())
                || !claim.termId().equals(page.termId()) || !claim.closureId().equals(page.closureId())
                || claim.expectedCount() != page.totalRegistrations()) {
            throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
        }

        int newRows = append(claim, page);
        int loaded = Math.addExact(claim.loaded(), newRows);
        if (loaded > claim.expectedCount()) throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
        if (page.nextCursor() != null) {
            if (newRows == 0 || loaded == claim.expectedCount() || Objects.equals(claim.cursor(), page.nextCursor())) {
                throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
            }
            runs.checkpoint(claim, loaded, page.nextCursor());
            return;
        }
        var fee = terms.frozenFee(claim.termId());
        if (loaded != claim.expectedCount() || fee == null || !fee.id().equals(locked.lifecycle().feePolicyId())
                || snapshots.violatesInvariants(claim.closureId(), fee.unitPrice())) {
            throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
        }
        var digest = snapshots.digest(claim.closureId());
        if (digest.count() != loaded || !digest.hash().equals(claim.expectedHash())) {
            throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
        }
        runs.freeze(claim, loaded);
    }

    private int append(Claim claim, FinalSnapshotPage page) {
        UUID last = snapshots.lastRegistration(claim.closureId());
        String previous = null;
        int newRows = 0;
        for (var row : page.rows()) {
            String id = row.registrationId().toString();
            if (!row.termId().equals(claim.termId()) || (previous != null && previous.compareTo(id) > 0)) {
                throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
            }
            previous = id;
            if (last != null && last.toString().compareTo(id) >= 0) {
                if (!row.equals(snapshots.row(claim.closureId(), row.registrationId()))) {
                    throw BillingFailure.SNAPSHOT_CONFLICT.rejection();
                }
            } else {
                snapshots.insert(claim.closureId(), row);
                last = row.registrationId();
                newRows++;
            }
        }
        return newRows;
    }

    private void recordFailure(Claim claim, String error, boolean retryable) {
        try {
            transaction.executeWithoutResult(status -> {
                terms.limits();
                terms.lockTerm(claim.termId());
                if (runs.locksCurrentClaim(claim)) runs.failed(claim, error, retryable);
            });
        } catch (DataAccessException | TransactionException unavailable) {
            LOG.log(System.Logger.Level.WARNING, "Billing could not record snapshot failure runId={0}, code={1}",
                    claim.runId(), error);
        }
    }
}
