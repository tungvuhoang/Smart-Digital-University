package vn.sdu.billing.application;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.billing.adapters.persistence.FeePolicyRepository;
import vn.sdu.billing.domain.FeePolicy;

public final class FeePolicyCommands {
    private static final long DEFAULT_PRICE = 450_000;
    private static final long MAX_VERSION = 9_007_199_254_740_991L;
    private static final String PUT = "FEE_POLICY_PUT";
    private static final String FREEZE = "FEE_POLICY_FREEZE";
    private static final Pattern ETAG = Pattern.compile("\"[1-9][0-9]*\"");
    private static final System.Logger LOGGER = System.getLogger(FeePolicyCommands.class.getName());
    private final FeePolicyRepository repository;
    private final TransactionTemplate transaction;

    public FeePolicyCommands(FeePolicyRepository repository, PlatformTransactionManager manager) {
        this.repository = repository;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public PutResult put(UUID termId, List<String> ifMatch, byte[] raw, Actor actor) {
        return mutate(PUT, termId, actor, () -> {
            long price = FeePolicyInputs.price(raw);
            if (ifMatch != null && (ifMatch.size() != 1 || !ETAG.matcher(ifMatch.getFirst()).matches())) {
                throw BillingFailure.INVALID_REQUEST.rejection();
            }
            var created = repository.insert(termId, price, false);
            if (created.isPresent()) {
                var policy = created.get();
                audit(PUT, policy.feePolicyId(), actor, "SUCCESS", null);
                return new PutResult(policy, true);
            }
            var policy = repository.lock(termId);
            if (policy.frozen()) {
                throw BillingFailure.IMMUTABLE_RESOURCE.rejection();
            }
            if (ifMatch == null) {
                throw BillingFailure.PRECONDITION_REQUIRED.rejection();
            }
            if (!("\"" + policy.version() + "\"").equals(ifMatch.getFirst())) {
                throw BillingFailure.VERSION_MISMATCH.rejection();
            }
            var updated = repository.update(termId, price, nextVersion(policy));
            audit(PUT, updated.feePolicyId(), actor, "SUCCESS", null);
            return new PutResult(updated, false);
        });
    }

    public FeePolicy freeze(UUID termId, byte[] raw, Actor actor) {
        return mutate(FREEZE, termId, actor, () -> {
            FeePolicyInputs.freeze(raw);
            var created = repository.insert(termId, DEFAULT_PRICE, true);
            if (created.isPresent()) {
                var policy = created.get();
                audit(FREEZE, policy.feePolicyId(), actor, "SUCCESS", null);
                return policy;
            }
            var current = repository.lock(termId);
            if (current.frozen()) {
                return current;
            }
            var frozen = repository.freeze(termId, nextVersion(current));
            audit(FREEZE, frozen.feePolicyId(), actor, "SUCCESS", null);
            return frozen;
        });
    }

    public FeePolicy read(UUID termId, Actor actor) {
        try {
            return repository.find(termId).orElseThrow(BillingFailure.RESOURCE_NOT_FOUND::rejection);
        } catch (DataAccessException failure) {
            throw operationalFailure("FEE_POLICY_READ", actor, failure);
        }
    }

    private <T> T mutate(String action, UUID termId, Actor actor, Supplier<T> operation) {
        try {
            return transaction.execute(status -> {
                repository.setTransactionLimits();
                return operation.get();
            });
        } catch (BillingFailure.Rejected rejected) {
            try {
                transaction.executeWithoutResult(status -> {
                    repository.setTransactionLimits();
                    UUID policyId = repository.find(termId).map(FeePolicy::feePolicyId).orElse(null);
                    audit(action, policyId, actor, "REJECTED", rejected.code());
                });
            } catch (DataAccessException | TransactionException failure) {
                throw operationalFailure(action, actor, failure);
            }
            throw rejected;
        } catch (DataAccessException | TransactionException failure) {
            throw operationalFailure(action, actor, failure);
        }
    }

    private void audit(String action, UUID policyId, Actor actor, String outcome, String reason) {
        repository.audit(actor.issuer(), actor.subject(), action, policyId, actor.correlationId(), outcome, reason);
    }

    private static BillingFailure.Rejected operationalFailure(String action, Actor actor, RuntimeException failure) {
        var code = switch (failure) {
            case CannotCreateTransactionException ignored -> BillingFailure.DEPENDENCY_UNAVAILABLE;
            case DataAccessResourceFailureException ignored -> BillingFailure.DEPENDENCY_UNAVAILABLE;
            case PessimisticLockingFailureException ignored -> BillingFailure.CONCURRENT_UPDATE_RETRY;
            default -> BillingFailure.INTERNAL_ERROR;
        };
        LOGGER.log(System.Logger.Level.ERROR, "action={0} correlationId={1} code={2}",
                action, actor.correlationId(), code.name());
        return code.rejection();
    }

    private static long nextVersion(FeePolicy policy) {
        if (policy.version() >= MAX_VERSION) {
            throw BillingFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }
        return Math.addExact(policy.version(), 1);
    }

    public record Actor(String issuer, String subject, UUID correlationId) {}

    public record PutResult(FeePolicy policy, boolean created) {}
}
