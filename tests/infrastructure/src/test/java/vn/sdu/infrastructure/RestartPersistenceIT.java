package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RestartPersistenceIT {
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir
    Path directory;

    @Test
    void retainsRowsAndMessages() throws Exception {
        try (var foundation = new FoundationCompose(directory)) {
            foundation.up();
            String proof = UUID.randomUUID().toString();
            String issuer = foundation.issuer();
            foundation.sql("CREATE TABLE s0_restart_probe (value uuid PRIMARY KEY)");
            foundation.sql("INSERT INTO s0_restart_probe(value) VALUES ('" + proof + "')");
            foundation.prepareBrokerProbe();
            String publish = """
                    {"properties":{"delivery_mode":2},"routing_key":"university.catalog.term-prepared.v1",
                    "payload":"%s","payload_encoding":"string"}
                    """.formatted(proof);
            assertTrue(JSON.readTree(foundation.brokerPost(
                    "/api/exchanges/sdu/sdu.domain.events.v1/publish", publish)).required("routed").asBoolean());

            foundation.restart();

            assertEquals(issuer, foundation.issuer());
            assertEquals(proof, foundation.sql("SELECT value FROM s0_restart_probe"));
            String delivery = foundation.brokerPost("/api/queues/sdu/sdu.enrollment.events.v1/get",
                    "{\"count\":1,\"ackmode\":\"ack_requeue_false\",\"encoding\":\"auto\"}");
            assertEquals(proof, JSON.readTree(delivery).required(0).required("payload").asString());
        }
    }
}
