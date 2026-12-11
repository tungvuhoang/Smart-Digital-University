package vn.sdu.integration.adapters.messaging;

import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import vn.sdu.integration.adapters.persistence.WorkerStore;
import vn.sdu.integration.adapters.persistence.WorkerStore.Claim;
import vn.sdu.integration.adapters.persistence.WorkerStore.ReadBack;
import vn.sdu.integration.adapters.persistence.WorkerStore.ReadBackOutcome;
import vn.sdu.integration.application.IntegrationCircuits;
import vn.sdu.integration.domain.EventJson;

@Component
@ConditionalOnProperty(name = "SDU_INTEGRATION_RECONCILE_ENABLED", havingValue = "true")
final class IntegrationReconciliationRoute extends RouteBuilder implements DisposableBean {
    private static final System.Logger LOG = System.getLogger(IntegrationReconciliationRoute.class.getName());
    private static final ReadBack UNVERIFIED = new ReadBack(ReadBackOutcome.UNVERIFIED, null, null);
    private final WorkerStore store;
    private final ProducerTemplate camel;
    private final IntegrationCircuits circuits;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore slots = new Semaphore(8);
    private final String owner = "reconcile:" + UUID.randomUUID();

    IntegrationReconciliationRoute(WorkerStore store, ProducerTemplate camel, IntegrationCircuits circuits) {
        this.store = store;
        this.camel = camel;
        this.circuits = circuits;
    }

    @Override
    public void configure() {
        errorHandler(noErrorHandler());
        from("timer:sdu-integration-reconcile?period=1000")
                .routeId("sdu-integration-reconcile")
                .process(exchange -> poll(exchange.getContext()));
    }

    private void poll(CamelContext context) {
        for (var target : List.of("MOODLE", "ACCOUNTING")) {
            var endpoint = context.getEndpoint(readBackEndpoint(target));
            if (context.getRoutes().stream().noneMatch(route -> route.getEndpoint() == endpoint
                    && context.getRouteController().getRouteStatus(route.getId()).isStarted())) continue;
            for (var candidate : store.reconciliationDue(target)) {
                if (!slots.tryAcquire()) break;
                executor.execute(() -> {
                    try {
                        reconcile(target, candidate);
                    } catch (RuntimeException failure) {
                        LOG.log(System.Logger.Level.WARNING, "Integration reconciliation interrupted ({0})",
                                failure.getClass().getSimpleName());
                    } finally {
                        slots.release();
                    }
                });
            }
        }
    }

    private void reconcile(String target, WorkerStore.Candidate candidate) {
        var circuit = circuits.forTarget(target);
        var admission = circuit.admit();
        if (admission == null) return;
        Boolean connectivityFailure = null;
        try {
            var claim = store.claimReconciliation(candidate, owner);
            if (claim == null) return;
            var reply = readBack(claim);
            connectivityFailure = reply.connectivityFailure();
            store.reconcile(claim, reply.evidence());
        } finally {
            circuit.finish(admission, connectivityFailure);
        }
    }

    private Probe readBack(Claim claim) {
        var headers = new HashMap<String, Object>();
        headers.put("resourceKey", claim.resourceKey());
        if (claim.mapping() != null) headers.put("moodleMapping", claim.mapping());
        try {
            var result = camel.requestBodyAndHeaders(readBackEndpoint(claim.target()) + "?block=false",
                    EventJson.JSON.readTree(claim.payload()), headers, JsonNode.class);
            return new Probe(evidence(claim, result), result.path("connectivityFailure").asBoolean(false));
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "Integration read-back unavailable ({0}, {1})",
                    claim.target(), failure.getClass().getSimpleName());
            return new Probe(UNVERIFIED, null);
        }
    }

    private static ReadBack evidence(Claim claim, JsonNode result) {
        var outcome = result.path("outcome").asString("");
        boolean accounting = "ACCOUNTING".equals(claim.target());
        if ("MATCHED".equals(outcome)) {
            String reference = result.path("reference").asString("");
            if (accounting && reference.isBlank()) return UNVERIFIED;
            return new ReadBack(ReadBackOutcome.MATCHED, null, accounting ? reference : null);
        }
        if ("MISMATCH".equals(outcome)) return new ReadBack(ReadBackOutcome.MISMATCH, "REMOTE_DRIFT", null);
        if (accounting && result.path("definitivePaymentConflict").asBoolean(false)) {
            return new ReadBack(ReadBackOutcome.CONFLICT, "IDEMPOTENCY_CONFLICT", null);
        }
        return UNVERIFIED;
    }

    private record Probe(ReadBack evidence, Boolean connectivityFailure) {}

    private static String readBackEndpoint(String target) {
        return "direct:integration-worker-" + target + "-readback";
    }

    @Override
    public void destroy() {
        executor.close();
    }
}
