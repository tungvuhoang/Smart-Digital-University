package vn.sdu.integration.application;

import java.util.Map;
import org.apache.camel.CamelExecutionException;
import org.apache.camel.ProducerTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import vn.sdu.integration.adapters.persistence.IntegrationCommandStore;
import vn.sdu.integration.adapters.persistence.IntegrationCommandStore.Identity;
import vn.sdu.integration.adapters.persistence.IntegrationCommandStore.Proof;
import vn.sdu.integration.adapters.persistence.IntegrationCommandStore.Rejected;
import vn.sdu.integration.adapters.persistence.IntegrationCommandStore.ReplayCandidate;
import vn.sdu.integration.adapters.persistence.MoodleMappingStore;
import vn.sdu.integration.domain.EventJson;

@Service
public class IntegrationReplay {
    private final IntegrationCommandStore commands;
    private final MoodleMappingStore mappings;
    private final ProducerTemplate camel;
    private final String moodleInstance;

    public IntegrationReplay(IntegrationCommandStore commands, MoodleMappingStore mappings, ProducerTemplate camel,
                             @Value("${MOODLE_INSTANCE_ID:moodle-demo}") String moodleInstance) {
        this.commands = commands;
        this.mappings = mappings;
        this.camel = camel;
        this.moodleInstance = moodleInstance;
    }

    public String replay(Identity identity, String reason) {
        String hash = IntegrationCommandStore.hash(reason);
        String existing;
        try {
            existing = commands.replayResult(identity, hash);
        } catch (Rejected error) {
            commands.rejectReplay(identity, reason, error);
            throw error;
        }
        if (existing != null) return existing;
        var observed = commands.replayCandidate(identity.id());
        Proof proof = observed != null && observed.replayable() && observed.version() == observed.headVersion()
                && identity.id().equals(observed.activeTask()) ? verify(observed) : null;
        return commands.replay(identity, hash, reason, observed, proof);
    }

    private Proof verify(ReplayCandidate task) {
        boolean moodle = "MOODLE".equals(task.target());
        var pair = moodle ? mappings.verifiedPair(moodleInstance, task.payload()) : null;
        if (moodle && pair == null) return new Proof(null, IntegrationCommandStore.notReplayable());
        try {
            String endpoint = "direct:integration-worker-" + task.target() + "-readback?block=false";
            var headers = moodle ? Map.<String, Object>of("moodleMapping", pair) : Map.<String, Object>of();
            var result = camel.requestBodyAndHeaders(endpoint, EventJson.JSON.readTree(task.payload()), headers, JsonNode.class);
            String outcome = result.required("outcome").asString();
            boolean verified = "MATCHED".equals(outcome) || "MISMATCH".equals(outcome);
            if (verified && !moodle && task.reference() != null
                    && !task.reference().equals(result.path("reference").asString(""))) verified = false;
            if (verified) return new Proof(pair, null);
            if ("NONRETRYABLE".equals(outcome)) return new Proof(null, IntegrationCommandStore.notReplayable());
            return new Proof(null, new Rejected(503, "DEPENDENCY_UNAVAILABLE"));
        } catch (CamelExecutionException unavailable) {
            return new Proof(null, new Rejected(503, "DEPENDENCY_UNAVAILABLE"));
        }
    }
}
