package vn.sdu.infrastructure;

import com.rabbitmq.client.AMQP;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.fail;

final class BillingInboxFixture implements AutoCloseable {
    static final String QUEUE = "sdu.billing.events.v1";
    static final String OPEN = "TermRegistrationOpened.v1";
    static final String CLOSED = "TermRegistrationClosed.v1";
    static final String CREATE = "EnrollmentCreated.v1";
    static final String CANCEL = "EnrollmentCancelled.v1";
    static final String OPEN_AT = "2026-12-05T00:00:00Z";
    static final String CLOSE_AT = "2026-12-05T02:00:00Z";
    static final String DUE_AT = "2026-12-31T00:00:00Z";
    static final JsonMapper JSON = new JsonMapper();

    final S1Applications apps;
    final CoreRecoveryBroker rabbit;

    BillingInboxFixture(Path path) {
        apps = new S1Applications(path);
        rabbit = new CoreRecoveryBroker(path.resolve("billing-broker"));
    }

    void start() throws Exception {
        start(null);
    }

    void start(Path realm) throws Exception {
        apps.start(realm);
        rabbit.start();
    }

    void startWithCommitTimestamps() throws Exception {
        apps.start(null, null, true);
        rabbit.start();
    }

    S1Applications.Application launch(String enrollment) throws Exception {
        return launch(enrollment, Map.of());
    }

    S1Applications.Application launch(String enrollment, Map<String, String> properties) throws Exception {
        var env = rabbit.environment("billing");
        env.putAll(Map.of("SDU_BILLING_INBOX_ENABLED", "true", "SDU_BILLING_ENROLLMENT_BASE_URL", enrollment,
                "SDU_BILLING_CLIENT_SECRET_FILE", apps.serviceSecret("billing").toString()));
        env.putAll(properties);
        return apps.launch("billing", env);
    }

    UUID policy(UUID term, long price) throws Exception {
        UUID policy = UUID.randomUUID();
        execute("""
                INSERT INTO term_fee_policies(fee_policy_id,term_id,unit_price_vnd,currency,status,version,frozen_at)
                VALUES (?,?,?,'VND','FROZEN',1,clock_timestamp())
                """, policy, term, price);
        return policy;
    }

    static ObjectNode lifecycle(UUID term, UUID policy, boolean closed, long version, long price) {
        var data = JSON.createObjectNode().put("termId", term.toString()).put("status", closed ? "CLOSED" : "OPEN")
                .put("termVersion", version).put("registrationOpenAt", OPEN_AT).put("registrationCloseAt", CLOSE_AT)
                .put("paymentDueAt", DUE_AT).put("feePolicyId", policy.toString()).put("unitPriceVnd", price)
                .put("readyAt", "2026-12-04T23:00:00Z").put("openedAt", OPEN_AT);
        if (closed) return data.put("closedAt", CLOSE_AT).put("closureId", UUID.randomUUID().toString())
                .put("registrationCount", 0).put("snapshotHash", "4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945");
        return data.putNull("closedAt").putNull("closureId").putNull("registrationCount").putNull("snapshotHash");
    }

    static ObjectNode registration(UUID term, UUID student, int credits) {
        return JSON.createObjectNode().put("termId", term.toString()).put("studentId", student.toString())
                .put("registrationId", UUID.randomUUID().toString()).put("sectionId", UUID.randomUUID().toString())
                .put("courseId", UUID.randomUUID().toString()).put("courseCode", "DBI101").put("credits", credits)
                .put("status", "ACTIVE").put("enrollmentPairVersion", 1).put("registeredAt", OPEN_AT).putNull("cancelledAt");
    }

    static ObjectNode cancel(ObjectNode created) {
        return created.deepCopy().put("status", "CANCELLED").put("enrollmentPairVersion", 2)
                .put("cancelledAt", "2026-12-05T01:00:00Z");
    }

    static ObjectNode event(String type, ObjectNode data) {
        boolean term = type.equals(OPEN) || type.equals(CLOSED);
        String occurredAt = switch (type) {
            case CLOSED -> data.required("closedAt").asString();
            case CANCEL -> data.required("cancelledAt").asString();
            default -> OPEN_AT;
        };
        return JSON.createObjectNode().put("eventId", UUID.randomUUID().toString()).put("eventType", type)
                .put("producer", "enrollment-service").put("occurredAt", occurredAt)
                .put("correlationId", UUID.randomUUID().toString()).putNull("causationId")
                .put("aggregateType", term ? "EnrollmentTerm" : "Registration")
                .put("aggregateId", data.required(term ? "termId" : "registrationId").asString())
                .put("aggregateVersion", term ? data.required("termVersion").asLong() : type.equals(CREATE) ? 1 : 2)
                .set("data", data);
    }

    void publish(ObjectNode event) throws Exception {
        String type = event.required("eventType").asString();
        String route = "university.enrollment." + switch (type) {
            case OPEN -> "term-opened";
            case CLOSED -> "term-closed";
            case CREATE -> "created";
            case CANCEL -> "cancelled";
            default -> throw new IllegalArgumentException("No fixture route for " + type);
        } + ".v1";
        var properties = new AMQP.BasicProperties.Builder().deliveryMode(2).contentType("application/json")
                .contentEncoding("UTF-8").type(type).messageId(event.required("eventId").asString())
                .correlationId(event.required("correlationId").asString()).build();
        try (var connection = rabbit.connect(); var channel = connection.createChannel()) {
            rabbit.replay(channel, route, properties, JSON.writeValueAsBytes(event));
        }
    }

    static UUID id(JsonNode data, String field) {
        return UUID.fromString(data.required(field).asString());
    }

    void execute(String sql, Object... args) throws Exception {
        try (var db = apps.connection("billing"); var statement = db.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
            statement.executeUpdate();
        }
    }

    long number(String sql, Object... args) throws Exception {
        return ((Number) scalar(sql, args)).longValue();
    }

    Object scalar(String sql, Object... args) throws Exception {
        try (var db = apps.connection("billing"); var statement = db.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getObject(1) : null;
            }
        }
    }

    void awaitReceipt(ObjectNode event) throws Exception {
        await("receipt " + event.required("eventType").asString(),
                () -> number("SELECT count(*) FROM inbox_events WHERE event_id=?", id(event, "eventId")) == 1);
    }

    static void await(String description, Condition condition) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(18).toNanos();
        do {
            if (condition.ready()) return;
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        fail("Timed out waiting for " + description);
    }

    @Override
    public void close() throws Exception {
        try {
            apps.close();
        } finally {
            rabbit.close();
        }
    }

    @FunctionalInterface
    interface Condition {
        boolean ready() throws Exception;
    }
}
