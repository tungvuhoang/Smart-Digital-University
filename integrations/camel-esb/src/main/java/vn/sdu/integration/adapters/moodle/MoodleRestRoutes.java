package vn.sdu.integration.adapters.moodle;

import org.apache.camel.Exchange;
import org.apache.camel.Message;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import vn.sdu.integration.adapters.persistence.MoodleMappingStore.Pair;
import vn.sdu.integration.domain.EventJson;

@Component
@ConditionalOnProperty(name = "MOODLE_BASE_URL")
class MoodleRestRoutes extends RouteBuilder {
    private final MoodleClient remote;

    MoodleRestRoutes(MoodleClient remote) {
        this.remote = remote;
    }

    @Override
    public void configure() {
        errorHandler(noErrorHandler());
        from("direct:integration-worker-MOODLE-readback").routeId("sdu-moodle-readback")
                .process(this::readBack);
        from("direct:integration-worker-MOODLE-mutation").routeId("sdu-moodle-mutation-dispatch")
                .choice().when(exchange -> shouldEnrol(exchange.getMessage())).to("direct:sdu-moodle-enrol")
                .otherwise().to("direct:sdu-moodle-unenrol").end();
        from("direct:sdu-moodle-enrol").routeId("sdu-moodle-enrol")
                .process(exchange -> mutate(exchange, true));
        from("direct:sdu-moodle-unenrol").routeId("sdu-moodle-unenrol")
                .process(exchange -> mutate(exchange, false));
    }

    private void readBack(Exchange exchange) {
        var message = exchange.getMessage();
        var pair = message.getHeader("moodleMapping", Pair.class);
        try {
            boolean enrolled = remote.enrolled(pair.student().externalId(), pair.section().externalId());
            reply(message, enrolled == shouldEnrol(message) ? "MATCHED" : "MISMATCH");
        } catch (MoodleClient.Failure failure) {
            reply(message, failure);
        }
    }

    private void mutate(Exchange exchange, boolean enrol) {
        var message = exchange.getMessage();
        var pair = message.getHeader("moodleMapping", Pair.class);
        try {
            remote.mutate(pair.student().externalId(), pair.section().externalId(), enrol);
            // The worker treats this as a protocol acknowledgement and performs post-mutation read-back.
            reply(message, "MATCHED");
        } catch (MoodleClient.Failure failure) {
            reply(message, failure);
        }
    }

    private static boolean shouldEnrol(Message message) {
        return switch (message.getBody(JsonNode.class).required("status").asString()) {
            case "ACTIVE" -> true;
            case "CANCELLED" -> false;
            default -> throw new IllegalArgumentException("Invalid Moodle desired state");
        };
    }

    private static void reply(Message message, String outcome) {
        message.setBody(EventJson.JSON.createObjectNode().put("outcome", outcome));
    }

    private static void reply(Message message, MoodleClient.Failure failure) {
        message.setBody(EventJson.JSON.createObjectNode()
                .put("outcome", failure.nonretryable ? "NONRETRYABLE" : "RETRYABLE")
                .put("code", failure.getMessage())
                .put("connectivityFailure", failure.connectivityFailure)
                .put("retryAfterSeconds", failure.retryAfterSeconds));
    }
}
