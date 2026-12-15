package vn.sdu.enrollment.application;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.enrollment.adapters.persistence.RegistrationIdempotencyRepository;
import vn.sdu.enrollment.adapters.persistence.RegistrationJdbc;
import vn.sdu.enrollment.application.RegistrationValidation.Rejected;

import static vn.sdu.enrollment.application.RegistrationValidation.Failure.*;

@Service
public final class RegistrationIdempotency {
    private static final JsonMapper JSON = new JsonMapper();
    private final RegistrationIdempotencyRepository repository;
    private final TransactionTemplate transaction;
    private final TransactionTemplate lookup;
    private final Timer preflightTime;
    private final Timer transactionStartTime;

    public RegistrationIdempotency(RegistrationIdempotencyRepository repository, PlatformTransactionManager manager,
                                   MeterRegistry metrics) {
        this.repository = repository;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        lookup = new TransactionTemplate(manager);
        lookup.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        lookup.setReadOnly(true);
        preflightTime = metrics.timer("sdu.enrollment.registration.student.preflight");
        transactionStartTime = metrics.timer("sdu.enrollment.registration.transaction.start");
    }

    public <Evidence> Execution execute(Request request, RegistrationDeadline deadline, Supplier<Evidence> preflight,
                                        Function<Evidence, Mutation> apply, Consumer<Response> audit) {
        return execute(request, deadline, preflight, apply, audit, ignored -> {}, ignored -> {});
    }

    <Evidence> Execution execute(Request request, RegistrationDeadline deadline, Supplier<Evidence> preflight,
                                 Function<Evidence, Mutation> apply, Consumer<Response> audit,
                                 Consumer<Evidence> validateRetry, Consumer<RuntimeException> observeFailure) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Registration preflight must start outside a transaction");
        }
        // Return the connection and discard transaction-local settings before calling Student.
        var stored = RegistrationJdbc.within(deadline, () -> lookup.execute(status -> repository.find(request)));
        if (stored.isPresent()) return replay(request, stored.get());
        var evidence = preflightTime.record(preflight);
        return RegistrationJdbc.within(deadline, () -> {
            for (int attempt = 0; ; attempt++) {
                deadline.requireDatabaseMillis();
                try {
                    return attempt(request, deadline, evidence, apply, audit);
                } catch (Rejected rejection) {
                    if (rejection.failure() == REQUEST_IN_PROGRESS) observeFailure.accept(rejection);
                    throw rejection;
                } catch (DataAccessException | TransactionException failure) {
                    // TransactionTemplate has finished the failed transaction before retry handling.
                    observeFailure.accept(failure);
                    if (attempt > 0 || !retryable(failure)) throw failure;
                    deadline.requireDatabaseMillis();
                    lookup.executeWithoutResult(status -> validateRetry.accept(evidence));
                }
            }
        });
    }

    private <Evidence> Execution attempt(Request request, RegistrationDeadline deadline, Evidence evidence,
                                         Function<Evidence, Mutation> apply, Consumer<Response> audit) {
        long starting = System.nanoTime();
        return transaction.execute(status -> {
            transactionStartTime.record(System.nanoTime() - starting, java.util.concurrent.TimeUnit.NANOSECONDS);
            while (!deadline.remaining().isZero()) {
                var claim = repository.claim(request);
                if (claim != null) {
                    var mutation = apply.apply(evidence);
                    repository.complete(claim, mutation);
                    audit.accept(mutation.response());
                    repository.prepareCommit();
                    return new Execution(mutation.response(), false);
                }
                // READ COMMITTED sees the winner in a new statement. Expiry can remove it concurrently.
                var winner = repository.find(request);
                if (winner.isPresent()) return replay(request, winner.get());
            }
            throw CONCURRENT_UPDATE_RETRY.reject();
        });
    }

    private static boolean retryable(RuntimeException failure) {
        return switch (RegistrationCommand.sqlState(failure)) {
            case "55P03", "40P01", "40001" -> true;
            case null, default -> false;
        };
    }

    private static Execution replay(Request request, Stored stored) {
        if (!request.hash().equals(stored.hash())) throw IDEMPOTENCY_KEY_REUSED.reject();
        return new Execution(stored.response(), true);
    }

    public record Identity(String issuer, String subject, String method, String path, String key) {}

    public record Request(Identity identity, String hash) {
        public static Request create(Identity identity, UUID sectionId) {
            var canonical = JSON.createObjectNode();
            canonical.putObject("body").put("sectionId", sectionId.toString());
            canonical.put("method", identity.method());
            canonical.put("path", identity.path());
            try {
                var digest = MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(canonical));
                return new Request(identity, HexFormat.of().formatHex(digest));
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException("SHA-256 unavailable", unavailable);
            }
        }
    }

    public record Response(UUID resourceId, int status, JsonNode body, Map<String, String> headers) {}

    public record Mutation(Response response, OffsetDateTime termCloseAt) {}

    public record Stored(String hash, Response response) {}

    public record Execution(Response response, boolean replay) {}
}
