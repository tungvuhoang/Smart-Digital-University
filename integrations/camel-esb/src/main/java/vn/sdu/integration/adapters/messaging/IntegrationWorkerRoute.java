package vn.sdu.integration.adapters.messaging;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.stereotype.Component;
import vn.sdu.integration.adapters.persistence.WorkerStore;
import vn.sdu.integration.adapters.persistence.WorkerStore.Claim;
import vn.sdu.integration.adapters.persistence.WorkerStore.Completion;
import vn.sdu.integration.adapters.persistence.WorkerStore.Outcome;
import vn.sdu.integration.application.IntegrationCircuit;
import vn.sdu.integration.application.IntegrationRetry;
import vn.sdu.integration.domain.EventJson;
import tools.jackson.databind.JsonNode;

@Component
@ConditionalOnProperty(name = "SDU_INTEGRATION_WORKER_ENABLED", havingValue = "true")
class IntegrationWorkerRoute extends RouteBuilder implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(IntegrationWorkerRoute.class.getName());
    private final WorkerStore store;
    private final ProducerTemplate camel;
    private final String owner = UUID.randomUUID().toString();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, TargetWorker> targets;

    IntegrationWorkerRoute(WorkerStore store, ProducerTemplate camel, ObjectProvider<Clock> clocks) {
        this.store = store;
        this.camel = camel;
        var clock = clocks.getIfAvailable(Clock::systemUTC);
        targets = Map.of("MOODLE", new TargetWorker(clock), "ACCOUNTING", new TargetWorker(clock));
    }

    @Override
    public void configure() {
        errorHandler(noErrorHandler());
        from("timer:integration-worker?period=1000").routeId("sdu-integration-worker")
                .process(exchange -> poll(exchange.getContext()));
    }

    private void poll(CamelContext context) {
        targets.forEach((target, worker) -> {
            // A target starts dispatch when its protocol routes are registered.
            if (!available(context, target, "readback") || !available(context, target, "mutation")) return;
            int free = worker.slots().availablePermits();
            for (int i = 0; i < free && worker.slots().tryAcquire(); i++) {
                executor.execute(() -> {
                    try {
                        runTurn(target, worker.circuit());
                    } finally {
                        worker.slots().release();
                    }
                });
            }
        });
    }

    private void runTurn(String target, IntegrationCircuit circuit) {
        var admission = circuit.admit();
        if (admission == null) return;
        Boolean connectivityFailure = null;
        try {
            var claim = claim(target);
            if (claim == null) return;
            if (claim.priorAttempts() >= IntegrationRetry.MAX_ATTEMPTS) {
                store.complete(claim, Completion.EXHAUSTED);
                return;
            }
            if (claim.mappingMissing()) {
                store.complete(claim, Completion.MAPPING_MISSING);
                return;
            }
            if (!store.debit(claim)) return;
            var result = request(claim, "readback");
            if (mismatch(result)) {
                if (!store.mayMutate(claim)) {
                    connectivityFailure = false;
                    return;
                }
                result = request(claim, "mutation");
                if (matched(result)) {
                    var accepted = result;
                    result = request(claim, "readback");
                    if ("ACCOUNTING".equals(claim.target()) && accepted.hasNonNull("reference")) {
                        result = compareAccountingAcceptance(accepted, result);
                    }
                }
            }
            connectivityFailure = result.path("connectivityFailure").asBoolean(false);
            store.complete(claim, completion(result));
        } catch (RuntimeException failure) {
            var cause = NestedExceptionUtils.getMostSpecificCause(failure);
            var state = cause instanceof java.sql.SQLException sql ? sql.getSQLState() : null;
            LOG.log(System.Logger.Level.WARNING, "Integration worker turn interrupted ({0}, SQLSTATE {1})",
                    cause.getClass().getSimpleName(), state);
        } finally {
            circuit.finish(admission, connectivityFailure);
        }
    }

    private Claim claim(String target) {
        for (var candidate : store.due(target)) {
            var claim = store.claim(candidate, owner);
            if (claim != null) return claim;
        }
        return null;
    }

    private JsonNode request(Claim claim, String operation) {
        var headers = new HashMap<String, Object>(Map.of("resourceKey", claim.resourceKey(),
                "remoteSerializationKey", claim.remoteKey(), "desiredVersion", claim.version(),
                "claimToken", claim.token(), "taskId", claim.candidate().taskId()));
        if (claim.mapping() != null) headers.put("moodleMapping", claim.mapping());
        return camel.requestBodyAndHeaders(endpoint(claim.target(), operation) + "?block=false",
                EventJson.JSON.readTree(claim.payload()), headers, JsonNode.class);
    }

    private static boolean mismatch(JsonNode result) {
        return "MISMATCH".equals(result.required("outcome").asString());
    }

    private static boolean matched(JsonNode result) {
        return "MATCHED".equals(result.required("outcome").asString());
    }

    private static JsonNode compareAccountingAcceptance(JsonNode submitted, JsonNode verified) {
        if (matched(verified)) {
            if (submitted.path("reference").equals(verified.path("reference"))
                    && submitted.path("acceptedAt").equals(verified.path("acceptedAt"))) return verified;
            return EventJson.JSON.createObjectNode().put("outcome", "NONRETRYABLE")
                    .put("code", "ACCOUNTING_ACCEPTANCE_CONFLICT");
        }
        if ("NONRETRYABLE".equals(verified.required("outcome").asString())) return verified;
        var retry = EventJson.JSON.createObjectNode();
        verified.properties().forEach(property -> retry.set(property.getKey(), property.getValue()));
        return retry.put("reference", submitted.required("reference").asString());
    }

    private static Completion completion(JsonNode reply) {
        boolean mismatch = mismatch(reply);
        var outcome = mismatch ? Outcome.RETRYABLE : Outcome.valueOf(reply.required("outcome").asString());
        String code = mismatch ? "READ_BACK_MISMATCH" : reply.path("code").asString(null);
        if (outcome != Outcome.MATCHED && (code == null || !code.matches("[A-Z0-9_]{1,100}"))) {
            throw new IllegalArgumentException("Invalid integration result code");
        }
        var floor = Duration.ofSeconds(Math.max(0, reply.path("retryAfterSeconds").asLong(0)));
        return new Completion(outcome, code, floor, reply.path("reference").asString(null));
    }

    private static boolean available(CamelContext context, String target, String operation) {
        var endpoint = context.getEndpoint(endpoint(target, operation));
        return context.getRoutes().stream().anyMatch(route -> route.getEndpoint() == endpoint
                && context.getRouteController().getRouteStatus(route.getId()).isStarted());
    }

    private static String endpoint(String target, String operation) {
        return "direct:integration-worker-" + target + "-" + operation;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }

    private record TargetWorker(IntegrationCircuit circuit, Semaphore slots) {
        TargetWorker(Clock clock) {
            this(new IntegrationCircuit(clock), new Semaphore(4));
        }
    }
}
