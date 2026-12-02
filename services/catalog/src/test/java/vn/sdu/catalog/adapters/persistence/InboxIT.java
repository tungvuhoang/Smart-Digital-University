package vn.sdu.catalog.adapters.persistence;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import vn.sdu.catalog.adapters.messaging.InboxEvent;
import vn.sdu.catalog.adapters.messaging.InboxEventValidator;
import vn.sdu.catalog.adapters.messaging.InboxHandler;
import vn.sdu.catalog.adapters.messaging.InboxListener;
import vn.sdu.catalog.adapters.messaging.InboxProcessor;

import static org.junit.jupiter.api.Assertions.*;

class InboxIT extends CatalogPostgresFixture {
    private static final String QUEUE = "sdu.catalog.events.v1";
    private static final String READY = "TermRegistrationReady.v1";
    private static final String ROUTE = "university.enrollment.term-ready.v1";
    private static final JsonMapper JSON = new JsonMapper();
    private static RabbitMQContainer rabbit;
    private static ConnectionFactory broker;
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();

    @BeforeAll
    void startBroker() throws Exception {
        var image = DockerImageName.parse(System.getProperty("sdu.rabbitmq.image"))
                .asCompatibleSubstituteFor("rabbitmq");
        String user = "inbox_it";
        String password = UUID.randomUUID().toString();
        rabbit = new RabbitMQContainer(image).withAdminUser(user).withAdminPassword(password)
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/rabbitmq/definitions.json")),
                        "/tmp/sdu-definitions.json");
        rabbit.start();
        assertEquals(0, rabbit.execInContainer("rabbitmqctl", "import_definitions",
                "/tmp/sdu-definitions.json").getExitCode());
        assertEquals(0, rabbit.execInContainer("rabbitmqctl", "set_permissions", "-p",
                "sdu", user, ".*", ".*", ".*").getExitCode());
        broker = new ConnectionFactory();
        broker.setHost(rabbit.getHost());
        broker.setPort(rabbit.getAmqpPort());
        broker.setUsername(user);
        broker.setPassword(password);
        broker.setVirtualHost("sdu");
        broker.setAutomaticRecoveryEnabled(false);
    }

    @AfterAll
    void stopBroker() {
        if (rabbit != null) rabbit.stop();
    }

    @Test
    void duplicateWithReorderedKeysPersistsCanonicalWholeData() throws Exception {
        UUID term = UUID.randomUUID();
        var event = event(term, 2);
        var id = eventId(event);
        var reversed = JSON.createObjectNode();
        for (String key : event.propertyNames().stream().sorted(java.util.Comparator.reverseOrder()).toList()) {
            reversed.set(key, event.get(key));
        }
        var reversedData = JSON.createObjectNode();
        var data = event.required("data");
        for (String key : data.propertyNames().stream().sorted(java.util.Comparator.reverseOrder()).toList()) {
            reversedData.set(key, data.get(key));
        }
        reversedData.put("termVersion", new java.math.BigDecimal("2.0"));
        reversed.set("data", reversedData);
        var listener = listener(this::mutate);
        double duplicates = counter("sdu.inbox.duplicates");
        try (var connection = broker.newConnection(); var channel = connection.createChannel()) {
            enqueue(channel, event);
            listener.onMessage(get(channel), channel);
            enqueue(channel, reversed);
            listener.onMessage(get(channel), channel);
            assertNull(channel.basicGet(QUEUE, false));
        }
        assertEquals(duplicates + 1, counter("sdu.inbox.duplicates"));
        assertEquals(1, effects(term));
        assertEquals("APPLIED", outcome(id));
        var stored = runtime.queryForObject("SELECT data_hash FROM inbox_events WHERE event_id=?", String.class, id);
        var independentlyCanonical = new org.erdtman.jcs.JsonCanonicalizer(event.required("data").toString());
        assertEquals(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(independentlyCanonical.getEncodedUTF8())), stored);
    }

    @Test
    void crashBeforeCommit() throws Exception {
        UUID term = UUID.randomUUID();
        var event = event(term, 2);
        var id = eventId(event);
        try (var connection = broker.newConnection()) {
            try (var channel = connection.createChannel()) {
                enqueue(channel, event);
                var crashing = listener(message -> {
                    mutate(message);
                    assertEquals("APPLIED", outcome(id));
                    throw new Crash();
                });
                assertThrows(Crash.class, () -> crashing.onMessage(get(channel), channel));
            }
            assertNull(outcome(id));
            assertEquals(0, effects(term));
            try (var channel = connection.createChannel()) {
                var delivery = get(channel);
                assertTrue(delivery.getMessageProperties().isRedelivered());
                listener(this::mutate).onMessage(delivery, channel);
                assertNull(channel.basicGet(QUEUE, false));
            }
        }
        assertEquals(1, effects(term));
    }

    @Test
    void crashAfterCommit() throws Exception {
        UUID term = UUID.randomUUID();
        var event = event(term, 2);
        var id = eventId(event);
        double duplicates = counter("sdu.inbox.duplicates");
        try (var connection = broker.newConnection()) {
            try (var channel = connection.createChannel()) {
                enqueue(channel, event);
                var interruptedAtAck = (Channel) Proxy.newProxyInstance(Channel.class.getClassLoader(),
                        new Class<?>[] {Channel.class}, (proxy, method, args) -> {
                            if ("basicAck".equals(method.getName())) {
                                assertEquals("APPLIED", outcome(id));
                                assertEquals(1, effects(term));
                                throw new IOException("Injected crash before sending ACK");
                            }
                            try {
                                return method.invoke(channel, args);
                            } catch (InvocationTargetException failure) {
                                throw failure.getCause();
                            }
                        });
                assertThrows(IOException.class,
                        () -> listener(this::mutate).onMessage(get(channel), interruptedAtAck));
            }
            try (var channel = connection.createChannel()) {
                var delivery = get(channel);
                assertTrue(delivery.getMessageProperties().isRedelivered());
                listener(this::mutate).onMessage(delivery, channel);
                assertNull(channel.basicGet(QUEUE, false));
            }
        }
        assertEquals(1, effects(term));
        assertEquals(duplicates + 1, counter("sdu.inbox.duplicates"));
    }

    @Test
    void projectionFailureRollback() throws Exception {
        UUID term = UUID.randomUUID();
        var event = event(term, 2);
        var id = eventId(event);
        var followup = (ObjectNode) JSON.readTree(Files.readAllBytes(
                ROOT.resolve("contracts/examples/section-published-v1.json")));
        var outboxId = UUID.randomUUID();
        followup.put("eventId", outboxId.toString()).put("causationId", id.toString())
                .put("correlationId", event.required("correlationId").asString());
        String canonical = new org.erdtman.jcs.JsonCanonicalizer(followup.toString()).getEncodedString();
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        double failures = counter("sdu.inbox.processing.failures");
        try (var connection = broker.newConnection(); var channel = connection.createChannel()) {
            enqueue(channel, event);
            var failOnce = new java.util.concurrent.atomic.AtomicBoolean(true);
            var listener = listener(message -> {
                assertEquals(0, effects(term));
                assertEquals(0, outboxCount(outboxId));
                mutate(message);
                runtime.update("""
                        INSERT INTO outbox_events(event_id,event_type,aggregate_type,aggregate_id,aggregate_version,
                            routing_key,correlation_id,payload,payload_hash,occurred_at,status,next_attempt_at)
                        VALUES (?,'SectionPublished.v1','Section',?,2,'university.catalog.section-published.v1',
                            ?,CAST(? AS jsonb),?,clock_timestamp(),'PENDING',clock_timestamp())
                        """, outboxId, UUID.fromString(followup.required("aggregateId").asString()),
                        message.correlationId(), canonical, hash);
                if (failOnce.compareAndSet(true, false)) {
                    runtime.execute("SELECT 1/0");
                }
            });
            listener.onMessage(get(channel), channel);
            assertNull(channel.basicGet(QUEUE, false));
        }
        assertEquals(failures + 1, counter("sdu.inbox.processing.failures"));
        assertEquals(1, effects(term));
        assertEquals(1, outboxCount(outboxId));
        assertEquals("APPLIED", outcome(id));
    }

    @Test
    void duplicateConflictQuarantined() throws Exception {
        UUID term = UUID.randomUUID();
        var event = event(term, 2);
        var id = eventId(event);
        double quarantined = counter("sdu.inbox.quarantines");
        try (var connection = broker.newConnection(); var channel = connection.createChannel()) {
            var listener = listener(this::mutate);
            send(channel, listener, event);
            String original = hash(id);
            event.put("correlationId", UUID.randomUUID().toString());
            send(channel, listener, event);
            send(channel, listener, event);
            ((ObjectNode) event.required("data")).put("readyAt", "2026-11-30T08:00:03Z");
            send(channel, listener, event);
            assertNull(channel.basicGet(QUEUE, false));
            assertEquals(original, hash(id));
        }
        assertEquals(2, dead(id, "EVENT_ID_CONFLICT"));
        assertEquals(quarantined + 2, counter("sdu.inbox.quarantines"));
        assertEquals(1, effects(term));
    }

    @Test
    void unsupportedVersionAndDuplicateJsonKeysQuarantined() throws Exception {
        UUID term = UUID.randomUUID();
        var event = event(term, 2);
        event.put("eventType", "TermRegistrationReady.v2");
        var id = eventId(event);
        try (var connection = broker.newConnection(); var channel = connection.createChannel()) {
            var listener = listener(this::mutate);
            send(channel, listener, event);
            var valid = event(UUID.randomUUID(), 2);
            byte[] invalid = valid.toString().replace("\"data\":{", "\"data\":{},\"data\":{")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            enqueue(channel, valid, invalid);
            listener.onMessage(get(channel), channel);
            assertNull(outcome(eventId(valid)));
            assertEquals(1, dead(eventId(valid), "INVALID_EVENT_SCHEMA"));
            assertNull(channel.basicGet(QUEUE, false));
        }
        assertNull(outcome(id));
        assertEquals(1, dead(id, "UNSUPPORTED_EVENT"));
        assertEquals(0, effects(term));
    }

    @Test
    void dbUnavailableNoAck() throws Exception {
        UUID term = UUID.randomUUID();
        var event = event(term, 2);
        var id = eventId(event);
        double failures = counter("sdu.inbox.processing.failures");
        var dataSource = (DriverManagerDataSource) runtime.getDataSource();
        var unavailable = new DriverManagerDataSource(dataSource.getUrl(), dataSource.getUsername(), "wrong-password");
        var inboxJdbc = new org.springframework.jdbc.core.JdbcTemplate(unavailable);
        var processor = new InboxProcessor(inboxJdbc, new JdbcTransactionManager(unavailable), new InboxEventValidator(),
                Map.of(READY, message -> mutate(message, inboxJdbc)), metrics);
        try (var connection = broker.newConnection(); var channel = connection.createChannel();
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            enqueue(channel, event);
            var delivery = get(channel);
            var running = executor.submit(() -> {
                new InboxListener(processor, metrics).onMessage(delivery, channel);
                return null;
            });
            try {
                await(() -> counter("sdu.inbox.processing.failures") > failures);
                assertFalse(running.isDone());
                assertNull(outcome(id));
                assertEquals(0, effects(term));
            } finally {
                unavailable.setPassword(dataSource.getPassword());
            }
            running.get(7, TimeUnit.SECONDS);
            assertNull(channel.basicGet(QUEUE, false));
        }
        assertEquals(1, effects(term));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentAggregateVersion(boolean sameEvent) throws Exception {
        UUID term = UUID.randomUUID();
        var latest = event(term, 4);
        var old = sameEvent ? latest : event(term, 3);
        double duplicates = counter("sdu.inbox.duplicates");
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var connection = broker.newConnection();
             var a = connection.createChannel(); var b = connection.createChannel();
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            enqueue(a, latest);
            enqueue(a, old);
            var first = get(a);
            var second = get(b);
            var listener = listener(event -> {
                mutate(event);
                if (event.version() == 4) {
                    started.countDown();
                    try {
                        assertTrue(release.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(failure);
                    }
                }
            });
            var newer = executor.submit(() -> { listener.onMessage(first, a); return null; });
            java.util.concurrent.Future<?> older;
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                older = executor.submit(() -> { listener.onMessage(second, b); return null; });
                await(() -> runtime.queryForObject("""
                        SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND NOT granted
                        """, Integer.class) > 0);
                assertNull(outcome(eventId(old)));
            } finally {
                release.countDown();
            }
            newer.get(5, TimeUnit.SECONDS);
            older.get(5, TimeUnit.SECONDS);
        }
        assertEquals("APPLIED", outcome(eventId(latest)));
        assertEquals(sameEvent ? "APPLIED" : "IGNORED_STALE", outcome(eventId(old)));
        assertEquals(duplicates + (sameEvent ? 1 : 0), counter("sdu.inbox.duplicates"));
        assertEquals(1, effects(term));
    }

    @Test
    void equalVersionAndHistoricalConflict() throws Exception {
        UUID term = UUID.randomUUID();
        var original = event(term, 2);
        var equal = event(term, 2);
        var conflict = event(term, 2);
        ((ObjectNode) conflict.required("data")).put("readyAt", "2026-11-30T08:00:03Z");
        var latest = event(term, 3);
        try (var connection = broker.newConnection(); var channel = connection.createChannel()) {
            var listener = listener(this::mutate);
            send(channel, listener, original);
            send(channel, listener, equal);
            send(channel, listener, conflict);
            send(channel, listener, latest);
            var historicConflict = conflict.deepCopy().put("eventId", UUID.randomUUID().toString());
            send(channel, listener, historicConflict);
            assertEquals(1, dead(eventId(historicConflict), "AGGREGATE_VERSION_CONFLICT"));
        }
        assertEquals("IGNORED_EQUAL", outcome(eventId(equal)));
        assertNull(outcome(eventId(conflict)));
        assertEquals(1, dead(eventId(conflict), "AGGREGATE_VERSION_CONFLICT"));
        assertEquals(2, effects(term));
    }

    @Test
    void runtimeInboxAppendOnly() throws Exception {
        var event = event(UUID.randomUUID(), 2);
        try (var connection = broker.newConnection(); var channel = connection.createChannel()) {
            send(channel, listener(this::mutate), event);
        }
        UUID id = eventId(event);
        for (String sql : List.of("UPDATE inbox_events SET outcome='IGNORED_STALE' WHERE event_id=?",
                "DELETE FROM inbox_events WHERE event_id=?")) {
            var denied = assertThrows(org.springframework.dao.DataAccessException.class, () -> runtime.update(sql, id));
            assertEquals("42501", ((java.sql.SQLException) denied.getMostSpecificCause()).getSQLState());
        }
        assertEquals("APPLIED", outcome(id));
    }

    private InboxListener listener(InboxHandler handler) throws IOException {
        return new InboxListener(new InboxProcessor(runtime, new JdbcTransactionManager(runtime.getDataSource()),
                new InboxEventValidator(), Map.of(READY, handler), metrics), metrics);
    }

    private void mutate(InboxEvent event) {
        mutate(event, runtime);
    }

    private static void mutate(InboxEvent event, org.springframework.jdbc.core.JdbcOperations jdbc) {
        jdbc.update("""
                INSERT INTO audit_records(audit_id,actor_issuer,actor_subject,action,resource_id,correlation_id,outcome)
                VALUES (?,'urn:sdu:test','inbox-fixture','TEST_EFFECT',?,?,'SUCCESS')
                """, UUID.randomUUID(), event.aggregateId(), event.eventId());
    }

    private int effects(UUID term) {
        return runtime.queryForObject("""
                SELECT count(*) FROM audit_records WHERE action='TEST_EFFECT' AND resource_id=?
                """, Integer.class, term);
    }

    private int outboxCount(UUID event) {
        return runtime.queryForObject("SELECT count(*) FROM outbox_events WHERE event_id=?", Integer.class, event);
    }

    private String outcome(UUID event) {
        return runtime.queryForList("SELECT outcome FROM inbox_events WHERE event_id=?", String.class, event)
                .stream().findFirst().orElse(null);
    }

    private String hash(UUID event) {
        return runtime.queryForObject("SELECT payload_hash FROM inbox_events WHERE event_id=?", String.class, event);
    }

    private int dead(UUID event, String reason) {
        return runtime.queryForObject("SELECT count(*) FROM dead_messages WHERE event_id=? AND error_code=?",
                Integer.class, event, reason);
    }

    private double counter(String name) {
        return metrics.counter(name).count();
    }

    private static ObjectNode event(UUID term, long version) throws IOException {
        var root = (ObjectNode) JSON.readTree(Files.readAllBytes(
                ROOT.resolve("contracts/examples/term-registration-ready-v1.json")));
        root.put("aggregateId", term.toString()).put("eventId", UUID.randomUUID().toString())
                .put("correlationId", UUID.randomUUID().toString()).put("aggregateVersion", version);
        ((ObjectNode) root.required("data")).put("termId", term.toString()).put("termVersion", version);
        return root;
    }

    private static UUID eventId(ObjectNode event) {
        return UUID.fromString(event.required("eventId").asString());
    }

    private static void send(Channel channel, InboxListener listener, ObjectNode event) throws Exception {
        enqueue(channel, event);
        listener.onMessage(get(channel), channel);
    }

    private static void enqueue(Channel channel, ObjectNode event) throws IOException {
        enqueue(channel, event, JSON.writeValueAsBytes(event));
    }

    private static void enqueue(Channel channel, ObjectNode event, byte[] body) throws IOException {
        var props = new AMQP.BasicProperties.Builder().contentType("application/json").contentEncoding("UTF-8")
                .deliveryMode(2).messageId(eventId(event).toString())
                .correlationId(event.required("correlationId").asString())
                .type(event.required("eventType").asString()).build();
        channel.basicPublish("sdu.domain.events.v1", ROUTE, true, props, body);
    }

    private static Message get(Channel channel) throws Exception {
        GetResponse result = null;
        var deadline = java.time.Instant.now().plus(Duration.ofSeconds(5));
        while (result == null && java.time.Instant.now().isBefore(deadline)) {
            result = channel.basicGet(QUEUE, false);
            if (result == null) Thread.sleep(20);
        }
        assertNotNull(result);
        var properties = new MessageProperties();
        properties.setConsumerQueue(QUEUE);
        properties.setReceivedRoutingKey(result.getEnvelope().getRoutingKey());
        properties.setDeliveryTag(result.getEnvelope().getDeliveryTag());
        properties.setRedelivered(result.getEnvelope().isRedeliver());
        properties.setMessageId(result.getProps().getMessageId());
        properties.setCorrelationId(result.getProps().getCorrelationId());
        properties.setType(result.getProps().getType());
        properties.setContentType(result.getProps().getContentType());
        properties.setContentEncoding(result.getProps().getContentEncoding());
        return new Message(result.getBody(), properties);
    }

    private static void await(java.util.function.BooleanSupplier done) throws InterruptedException {
        var deadline = java.time.Instant.now().plusSeconds(3);
        while (!done.getAsBoolean() && java.time.Instant.now().isBefore(deadline)) Thread.sleep(20);
        assertTrue(done.getAsBoolean());
    }

    private static final class Crash extends Error {}
}
