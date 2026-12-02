package vn.sdu.catalog.application;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.catalog.adapters.http.BillingFeePolicyClient;
import vn.sdu.catalog.adapters.http.BillingFeePolicyClient.FreezeFailure;
import vn.sdu.catalog.adapters.persistence.CatalogRepository;
import vn.sdu.catalog.domain.CatalogRecords.FrozenFeePolicy;
import vn.sdu.catalog.domain.CatalogRecords.PreparationJob;
import vn.sdu.catalog.domain.CatalogRecords.PreparationOrigin;
import vn.sdu.catalog.domain.CatalogRecords.Term;

public final class PreparationWorker {
    private static final String ACTION = "TERM_PREPARE_WORKER";
    private static final System.Logger LOGGER = System.getLogger(PreparationWorker.class.getName());
    private final CatalogRepository repository;
    private final BillingFeePolicyClient billing;
    private final TransactionTemplate transactions;
    private final String workerIssuer;
    private final String workerSubject;

    public PreparationWorker(CatalogRepository repository, BillingFeePolicyClient billing,
                             PlatformTransactionManager manager, String workerIssuer, String workerSubject) {
        this.repository = repository;
        this.billing = billing;
        this.workerIssuer = workerIssuer;
        this.workerSubject = workerSubject;
        transactions = new TransactionTemplate(manager);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(fixedDelay = 1000)
    public void runNext() {
        try {
            claim().ifPresent(this::process);
        } catch (CatalogFailure.Rejected failure) {
            LOGGER.log(System.Logger.Level.ERROR, "action={0} code={1}", ACTION, failure.code());
        } catch (DataAccessException | TransactionException failure) {
            LOGGER.log(System.Logger.Level.ERROR, "action={0} code={1}", ACTION, "DEPENDENCY_UNAVAILABLE");
        }
    }

    private Optional<Work> claim() {
        return transactions.execute(status -> {
            repository.setPreparationTransactionLimits();
            return repository.claimPreparation(UUID.randomUUID()).map(job -> new Work(job,
                    repository.findPreparationOrigin(job.termId(), job.id())
                            .orElseThrow(CatalogFailure.RESOURCE_INTEGRITY_BLOCKED::rejection)));
        });
    }

    private void process(Work work) {
        FrozenFeePolicy policy;
        try {
            // The lease transaction finishes before either the token request or the freeze request begins.
            policy = billing.freeze(work.job().termId(), work.origin().correlationId());
        } catch (FreezeFailure failure) {
            fail(work, failure.code(), failure.retryable());
            return;
        }

        try {
            finish(work, policy);
        } catch (CatalogFailure.Rejected failure) {
            fail(work, failure.code(), failure.status() == 503
                    && !CatalogFailure.RESOURCE_INTEGRITY_BLOCKED.name().equals(failure.code()));
        } catch (DataAccessException | TransactionException failure) {
            fail(work, CatalogFailure.INTERNAL_ERROR.name(), true);
        }
    }

    private void finish(Work work, FrozenFeePolicy policy) {
        transactions.executeWithoutResult(status -> {
            repository.setPreparationTransactionLimits();
            var term = lockTerm(work.job().termId());
            var claim = lockCurrentClaim(work);
            if (claim.isEmpty()) {
                return;
            }
            var job = claim.get();
            if (!"PREPARING".equals(term.preparationStatus()) || !job.manifestHash().equals(term.manifestHash())) {
                throw CatalogFailure.RESOURCE_INTEGRITY_BLOCKED.rejection();
            }
            var manifest = PreparationManifest.restore(term);
            long version = CatalogDraftCommands.incrementVersion(term.version());
            var at = repository.clockTime();
            var correlationId = work.origin().correlationId();
            var event = TermPreparedEvent.create(manifest, term.manifestHash(), version, at, policy, correlationId);
            repository.markTermPrepared(term.id(), policy.id(), version, at);
            repository.addTermPrepared(event.id(), term.id(), version, correlationId, event.body(), event.hash(), at);
            audit(work, "SUCCESS", null, "SUCCESS");
            settle(job, "SUCCESS", null, 0);
        });
    }

    private void fail(Work work, String reason, boolean retryable) {
        transactions.executeWithoutResult(status -> {
            repository.setPreparationTransactionLimits();
            lockTerm(work.job().termId());
            var claim = lockCurrentClaim(work);
            if (claim.isEmpty()) {
                return;
            }
            var job = claim.get();
            String state = retryable ? "RETRYING" : "FAILED";
            int delay = retryable ? Math.min(60, 1 << Math.min(job.attempts() - 1, 6)) : 0;
            settle(job, state, reason, delay);
            audit(work, "FAILED", reason, state);
        });
    }

    private Term lockTerm(UUID termId) {
        return repository.lockTerm(termId).orElseThrow(CatalogFailure.RESOURCE_INTEGRITY_BLOCKED::rejection);
    }

    private Optional<PreparationJob> lockCurrentClaim(Work work) {
        return repository.lockPreparationClaim(work.job().id(), work.job().claimToken())
                .filter(job -> job.leaseUntil().isAfter(repository.clockTime()));
    }

    private void settle(PreparationJob job, String status, String reason, int delay) {
        if (!repository.finishPreparationClaim(job, status, reason, delay)) {
            throw CatalogFailure.CONCURRENT_UPDATE_RETRY.rejection();
        }
    }

    private void audit(Work work, String outcome, String reason, String status) {
        repository.addAudit(workerIssuer, workerSubject, ACTION, work.job().termId(),
                work.origin().correlationId(), outcome, reason, PreparationManifest.json(Map.of(
                        "jobId", work.job().id().toString(), "jobStatus", status)));
    }

    private record Work(PreparationJob job, PreparationOrigin origin) {}
}
