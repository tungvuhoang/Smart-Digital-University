package vn.sdu.catalog.adapters.persistence;

import com.rabbitmq.client.ConnectionFactory;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import vn.sdu.catalog.adapters.messaging.OutboxPublisher;
import vn.sdu.catalog.adapters.messaging.OutboxSender;
import vn.sdu.catalog.adapters.messaging.OutboxStore;
import vn.sdu.catalog.adapters.messaging.OutboxTopology;
import vn.sdu.catalog.application.CatalogDraftCommands;

import static org.junit.jupiter.api.Assertions.*;

class OutboxIT extends CatalogPostgresFixture {
    private static final String ROUTE = "university.catalog.section-published.v1";
    private static final String EXCHANGE = "sdu.domain.events.v1";
    private static final String ENROLLMENT = "sdu.enrollment.events.v1";
    private static final String ANALYTICS = "sdu.analytics.events.v1";
    private static final String USER = "outbox_it";
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static RabbitMQContainer rabbit;
    private static CachingConnectionFactory spring;
    private static ConnectionFactory broker;

    @BeforeAll
    static void startBroker() throws Exception {
        var image = DockerImageName.parse(System.getProperty("sdu.rabbitmq.image"))
                .asCompatibleSubstituteFor("rabbitmq");
        String definitions = "/tmp/sdu-definitions.json";
        rabbit = new RabbitMQContainer(image).withAdminUser(USER).withAdminPassword(PASSWORD)
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/rabbitmq/definitions.json")),
                        definitions);
        rabbit.start();
        assertEquals(0, rabbit.execInContainer("rabbitmqctl", "import_definitions", definitions).getExitCode());
        assertEquals(0, rabbit.execInContainer("rabbitmqctl", "set_permissions", "-p",
                "sdu", USER, ".*", ".*", ".*").getExitCode());
        broker = new ConnectionFactory();
        broker.setHost(rabbit.getHost());
        broker.setPort(rabbit.getAmqpPort());
        broker.setUsername(USER);
        broker.setPassword(PASSWORD);
        broker.setVirtualHost("sdu");
        broker.setConnectionTimeout(1000);
        spring = new CachingConnectionFactory(broker);
        spring.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        spring.setPublisherReturns(true);
    }

    @AfterAll
    static void stopBroker() {
        if (spring != null) spring.destroy();
        if (rabbit != null) rabbit.stop();
    }

    @Test
    void brokerDownRetains() {
        var offline = new CachingConnectionFactory("localhost", 1);
        offline.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        offline.setPublisherReturns(true);
        var meter = new SimpleMeterRegistry();
        try {
            UUID event = insert();
            worker(offline, meter, allowed -> true, Duration.ofMillis(250)).runOnce();
            assertEquals("PENDING", state(event));
            assertEquals(1, meter.counter("sdu.outbox.confirm.failures").count());
            assertTrue(meter.get("sdu.outbox.pending").gauge().value() >= 1);
            assertTrue(meter.get("sdu.outbox.oldest.unpublished.age").gauge().value() > 0);
            due(event);
            worker(spring, meter, allowed -> true, Duration.ofSeconds(5)).runOnce();
            assertEquals("PUBLISHED", state(event));
        } finally {
            offline.destroy();
        }
    }

    @Test
    void mandatoryReturnNotPublished() throws Exception {
        bind(false, ENROLLMENT, ANALYTICS);
        var meter = new SimpleMeterRegistry();
        try {
            UUID event = insert();
            worker(spring, meter, allowed -> true, Duration.ofSeconds(5)).runOnce();
            assertEquals("PENDING", state(event));
            assertEquals(1, meter.counter("sdu.outbox.mandatory.returns").count());
            assertEquals("MANDATORY_RETURN", runtime.queryForObject(
                    "SELECT last_error_code FROM outbox_events WHERE event_id=?", String.class, event));
            postpone(event);
        } finally {
            bind(true, ENROLLMENT, ANALYTICS);
        }
    }

    @Test
    void confirmTimeoutRetry() {
        var meter = new SimpleMeterRegistry();
        UUID event = insert();
        var transport = new RabbitTemplate(spring) {
            @Override
            public void send(String exchange, String route, org.springframework.amqp.core.Message message,
                             CorrelationData result) {
                // Fault injection after a real broker send. The result is lost to the publisher.
                super.send(exchange, route, message, new CorrelationData(UUID.randomUUID().toString()));
                assertDoesNotThrow(() -> assertClaimCommitted(event));
            }
        };
        transport.setMandatory(true);
        publisher(transport, meter, allowed -> true, Duration.ofMillis(200)).runOnce();
        assertEquals("PENDING", state(event));
        assertEquals("CONFIRM_TIMEOUT", runtime.queryForObject(
                "SELECT last_error_code FROM outbox_events WHERE event_id=?", String.class, event));
        due(event);
        worker(spring, meter, allowed -> true, Duration.ofSeconds(5)).runOnce();
        assertEquals("PUBLISHED", state(event));
    }

    @Test
    void expiredClaimRecovery() {
        var meter = new SimpleMeterRegistry();
        UUID event = insert();
        var store = store();
        var first = store.claim().claims().getFirst();
        assertEquals(event, first.eventId());
        worker(spring, meter, allowed -> true, Duration.ofSeconds(5)).runOnce();
        assertEquals(0, meter.counter("sdu.outbox.expired.leases").count());
        assertEquals("PUBLISHING", state(event));
        expire(event);
        worker(spring, meter, allowed -> true, Duration.ofSeconds(5)).runOnce();
        assertEquals(1, meter.counter("sdu.outbox.expired.leases").count());
        assertEquals("PUBLISHED", state(event));
    }

    @Test
    void crashAfterPublishDuplicate() throws Exception {
        var meter = new SimpleMeterRegistry();
        try (var connection = broker.newConnection();
             var channel = connection.createChannel()) {
            channel.queuePurge(ENROLLMENT);
            UUID event = insert();
            var original = store().claim().claims().getFirst();
            var sender = new OutboxSender(template(spring), Duration.ofSeconds(5));
            assertNull(sender.send(java.util.List.of(original)).get(original.eventId()));
            // The committed claim outlives the publisher that delivered its message.
            assertEquals("PUBLISHING", state(event));
            expire(event);
            worker(spring, meter, allowed -> true, Duration.ofSeconds(5)).runOnce();
            assertEquals("PUBLISHED", state(event));
            var first = channel.basicGet(ENROLLMENT, true);
            var second = channel.basicGet(ENROLLMENT, true);
            assertNotNull(first);
            assertNotNull(second);
            assertEquals(event.toString(), first.getProps().getMessageId());
            assertEquals(first.getProps().getMessageId(), second.getProps().getMessageId());
            assertArrayEquals(first.getBody(), second.getBody());
            assertEquals(runtime.queryForObject("SELECT payload_hash FROM outbox_events WHERE event_id=?",
                            String.class, event),
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(first.getBody())));
            assertEquals(2, first.getProps().getDeliveryMode());
            assertEquals(1, runtime.queryForObject(
                    "SELECT count(*) FROM outbox_events WHERE status='PUBLISHED' AND event_id=?",
                    Integer.class, event));
        }
    }

    @Test
    void missingSubscriberBlocks() throws Exception {
        var topology = new OutboxTopology(URI.create("http://" + rabbit.getHost() + ":" + rabbit.getHttpPort()),
                USER, PASSWORD, ROOT.resolve("infra/rabbitmq/definitions.json").toUri().toURL().openStream());
        bind(false, ANALYTICS);
        var meter = new SimpleMeterRegistry();
        try {
            UUID event = insert();
            var publisher = worker(spring, meter, topology, Duration.ofSeconds(5));
            publisher.runOnce();
            assertEquals("PENDING", state(event));
            assertEquals("DEGRADED", publisher.health().getStatus().getCode());
            assertEquals(0, meter.counter("sdu.outbox.mandatory.returns").count());
            bind(true, ANALYTICS);
            due(event);
            publisher.runOnce();
            assertEquals("PUBLISHED", state(event));
        } finally {
            bind(true, ANALYTICS);
        }
    }

    @Test
    void staleConfirmIgnored() {
        UUID event = insert();
        var store = store();
        var old = store.claim().claims().getFirst();
        var sender = new OutboxSender(template(spring), Duration.ofSeconds(5));
        var oldConfirm = sender.send(java.util.List.of(old));
        assertTrue(oldConfirm.containsKey(event));
        assertNull(oldConfirm.get(event));
        expire(event);
        var current = store.claim().claims().getFirst();
        assertNotEquals(old.token(), current.token());
        assertFalse(store.complete(old, null));
        assertEquals("PUBLISHING", state(event));
        var currentConfirm = sender.send(java.util.List.of(current));
        assertTrue(currentConfirm.containsKey(event));
        assertNull(currentConfirm.get(event));
        assertTrue(store.complete(current, null));
        assertEquals("PUBLISHED", state(event));
    }

    @Test
    void archiveSupportsRecoveryAfterBindingRace() throws Exception {
        var topology = new OutboxTopology(URI.create("http://" + rabbit.getHost() + ":" + rabbit.getHttpPort()),
                USER, PASSWORD, ROOT.resolve("infra/rabbitmq/definitions.json").toUri().toURL().openStream());
        assertTrue(topology.refresh());
        try (var connection = broker.newConnection(); var channel = connection.createChannel()) {
            channel.queuePurge(ANALYTICS);
            channel.queuePurge(ENROLLMENT);
            bind(false, ANALYTICS);
            UUID event = insert();
            try {
                // The topology changed immediately after a valid observation.
                worker(spring, new SimpleMeterRegistry(), topology::permits, Duration.ofSeconds(5)).runOnce();
                assertEquals("PUBLISHED", state(event));
                var surviving = channel.basicGet(ENROLLMENT, true);
                assertNotNull(surviving);
                assertNull(channel.basicGet(ANALYTICS, true));
                bind(true, ANALYTICS);
                assertTrue(topology.refresh());
                var archived = store().archived(event).orElseThrow();
                var result = new OutboxSender(template(spring), Duration.ofSeconds(5)).send(java.util.List.of(archived));
                assertTrue(result.containsKey(event));
                assertNull(result.get(event));
                var recovered = channel.basicGet(ANALYTICS, true);
                assertNotNull(recovered);
                assertEquals(event.toString(), recovered.getProps().getMessageId());
                assertArrayEquals(surviving.getBody(), recovered.getBody());
                assertEquals("PUBLISHED", state(event));
            } finally {
                bind(true, ANALYTICS);
            }
        }
    }

    private OutboxStore store() {
        return new OutboxStore(runtime, new JdbcTransactionManager(runtime.getDataSource()));
    }

    private OutboxPublisher worker(CachingConnectionFactory factory, SimpleMeterRegistry meter,
                                   OutboxPublisher.Topology topology, Duration timeout) {
        return publisher(template(factory), meter, topology, timeout);
    }

    private OutboxPublisher publisher(RabbitTemplate template, SimpleMeterRegistry meter,
                                      OutboxPublisher.Topology topology, Duration timeout) {
        return new OutboxPublisher(store(), new OutboxSender(template, timeout), topology, meter);
    }

    private static RabbitTemplate template(CachingConnectionFactory factory) {
        var template = new RabbitTemplate(factory);
        template.setMandatory(true);
        return template;
    }

    private UUID insert() {
        var commands = new CatalogDraftCommands(new CatalogRepository(runtime),
                new JdbcTransactionManager(runtime.getDataSource()));
        var actor = new CatalogDraftCommands.Actor("urn:sdu:test", "academic-admin", UUID.randomUUID());
        var term = commands.createTerm(bytes("""
                {"code":"%s","name":"Term","registrationOpenAt":"2027-01-01T00:00:00Z",
                    "registrationCloseAt":"2027-01-02T00:00:00Z","paymentDueAt":"2027-01-03T00:00:00Z"}
                """.formatted(UUID.randomUUID())), actor);
        var course = commands.createCourse(bytes("""
                {"code":"%s","name":"Database","defaultCredits":3}
                """.formatted(UUID.randomUUID())), actor);
        var section = commands.createSection(bytes("""
                {"termId":"%s","courseId":"%s","sectionCode":"S","credits":3,"capacity":40,
                    "scheduleSlots":[{"dayOfWeek":1,"startTime":"08:00:00","endTime":"10:00:00"}]}
                """.formatted(term.id(), course.id())), actor).section();
        commands.publishSection(section.id(), bytes("{}"), actor);
        return runtime.queryForObject("SELECT event_id FROM outbox_events WHERE aggregate_id=?", UUID.class, section.id());
    }

    private static byte[] bytes(String json) {
        return json.getBytes(StandardCharsets.UTF_8);
    }

    private String state(UUID event) {
        return runtime.queryForObject("SELECT status FROM outbox_events WHERE event_id=?", String.class, event);
    }

    private void assertClaimCommitted(UUID event) throws Exception {
        try (var db = runtime.getDataSource().getConnection(); var query = db.prepareStatement("""
                SELECT status FROM outbox_events WHERE event_id=? FOR UPDATE NOWAIT
                """)) {
            query.setObject(1, event);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("PUBLISHING", rows.getString(1));
            }
        }
    }

    private void expire(UUID event) {
        runtime.update("UPDATE outbox_events SET lease_until=clock_timestamp()-interval '1s' WHERE event_id=?", event);
    }

    private void due(UUID event) {
        runtime.update("UPDATE outbox_events SET next_attempt_at=clock_timestamp() WHERE event_id=?", event);
    }

    private void postpone(UUID event) {
        runtime.update("UPDATE outbox_events SET next_attempt_at=clock_timestamp()+interval '1h' WHERE event_id=?", event);
    }

    private static void bind(boolean present, String... queues) throws Exception {
        try (var connection = broker.newConnection(); var channel = connection.createChannel()) {
            for (String queue : queues) {
                if (present) channel.queueBind(queue, EXCHANGE, ROUTE);
                else channel.queueUnbind(queue, EXCHANGE, ROUTE);
            }
        }
    }
}
