package vn.sdu.enrollment.application;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.enrollment.adapters.persistence.RegistrationIdempotencyRepository;

import static vn.sdu.enrollment.application.RegistrationValidation.Failure.*;

@Service
public final class RegistrationIdempotency {
    private static final JsonMapper JSON = new JsonMapper();
    private final RegistrationIdempotencyRepository repository;
    private final TransactionTemplate transaction;

    public RegistrationIdempotency(RegistrationIdempotencyRepository repository, PlatformTransactionManager manager) {
        this.repository = repository;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public <Evidence> Execution execute(Request request, RegistrationDeadline deadline, Supplier<Evidence> preflight,
                                        Function<Evidence, Mutation> apply, Consumer<Response> audit) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Registration preflight must start outside a transaction");
        }
        var stored = repository.find(request);
        if (stored.isPresent()) return replay(request, stored.get());
        var evidence = preflight.get();
        return transaction.execute(status -> {
            while (!deadline.remaining().isZero()) {
                var claim = repository.claim(request, deadline);
                if (claim != null) {
                    repository.boundWaits(deadline);
                    var mutation = apply.apply(evidence);
                    repository.complete(claim, mutation);
                    audit.accept(mutation.response());
                    if (deadline.remaining().isZero()) throw CONCURRENT_UPDATE_RETRY.reject();
                    return new Execution(mutation.response(), false);
                }
                // READ COMMITTED sees the winner in a new statement. Expiry can remove it concurrently.
                var winner = repository.find(request);
                if (winner.isPresent()) return replay(request, winner.get());
            }
            throw CONCURRENT_UPDATE_RETRY.reject();
        });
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
