package vn.sdu.enrollment.adapters.messaging;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.ConnectionFactory;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository;
import vn.sdu.enrollment.application.RegistrationDecision;
import vn.sdu.enrollment.application.RegistrationValidation;
import vn.sdu.enrollment.application.RegistrationValidation.Evidence;
import vn.sdu.enrollment.application.RegistrationValidation.Failure;
import vn.sdu.enrollment.application.RegistrationValidation.Rejected;

import static java.nio.charset.StandardCharsets.UTF_8;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class EnrollmentInboxIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final JsonMapper JSON = new JsonMapper();
    private static final UUID LEGACY = UUID.randomUUID();
    private static final String HASH = "a".repeat(64);
    private static final String SECTION = "SectionPublished.v1";
    private static final String SECTION_ROUTE = "university.catalog.section-published.v1";
    private static final String PREPARED = "TermRegistrationPrepared.v1";
    private static final String PREPARED_ROUTE = "university.catalog.term-prepared.v1";
    private static PostgreSQLContainer<?> postgres;
    private static GenericContainer<?> rabbit;
    private static ConnectionFactory broker;
    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate jdbc;

    @TempDir
    static Path secrets;

    @BeforeAll
    static void migrateExistingV1() throws Exception {
        var image = DockerImageName.parse(System.getProperty("sdu.postgres.image"))
                .asCompatibleSubstituteFor("postgres");
        for (String service : List.of("student", "catalog", "enrollment", "billing", "analytics", "integration",
                "legacy_accounting", "keycloak")) {
            for (String role : List.of("migration", "runtime")) {
                Files.writeString(secrets.resolve(service + "_" + role), UUID.randomUUID().toString());
            }
        }
        postgres = new PostgreSQLContainer<>(image).withDatabaseName("postgres")
                .withUsername("sdu_admin").withPassword(UUID.randomUUID().toString())
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/sql/bootstrap.sh"), 0755),
                        "/docker-entrypoint-initdb.d/10-sdu-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(secrets), "/run/secrets/sdu-db")
                .withEnv("SDU_DB_PASSWORD_DIR", "/run/secrets/sdu-db");
        postgres.start();
        String url = "jdbc:postgresql://%s:%d/enrollment_db".formatted(postgres.getHost(), postgres.getMappedPort(5432));
        String migrationPassword = Files.readString(secrets.resolve("enrollment_migration"));
        assertEquals(1, Flyway.configure().dataSource(url, "enrollment_migration", migrationPassword)
                .target("1").load().migrate().migrationsExecuted);
        dataSource = new DriverManagerDataSource(url, "enrollment_runtime",
                Files.readString(secrets.resolve("enrollment_runtime")));
        jdbc = new JdbcTemplate(dataSource);
        jdbc.update("""
                INSERT INTO inbox_events (consumer_name,event_id,event_type,payload_hash,processed_at,outcome)
                VALUES (?,?, 'SectionPublished.v1', ?, clock_timestamp(),'APPLIED')
                """, InboxEventValidator.QUEUE, LEGACY, HASH);
        var flyway = Flyway.configure().dataSource(url, "enrollment_migration", migrationPassword).load();
        assertEquals(1, flyway.migrate().migrationsExecuted);
        flyway.validate();
        assertEquals(0, flyway.migrate().migrationsExecuted);

        String password = UUID.randomUUID().toString();
        rabbit = new GenericContainer<>(DockerImageName.parse(System.getProperty("sdu.rabbitmq.image")))
                .withExposedPorts(5672).withEnv("RABBITMQ_DEFAULT_USER", "inbox_it")
                .withEnv("RABBITMQ_DEFAULT_PASS", password)
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/rabbitmq/definitions.json")),
                        "/tmp/sdu-definitions.json")
                .waitingFor(Wait.forLogMessage(".*Server startup complete.*\\n", 1))
                .withStartupTimeout(Duration.ofMinutes(2));
        rabbit.start();
        assertEquals(0, rabbit.execInContainer("rabbitmqctl", "import_definitions", "/tmp/sdu-definitions.json")
                .getExitCode());
        assertEquals(0, rabbit.execInContainer("rabbitmqctl", "set_permissions", "-p", "sdu", "inbox_it",
                ".*", ".*", ".*").getExitCode());
        broker = new ConnectionFactory();
        broker.setHost(rabbit.getHost());
        broker.setPort(rabbit.getMappedPort(5672));
        broker.setUsername("inbox_it");
        broker.setPassword(password);
        broker.setVirtualHost("sdu");
        broker.setAutomaticRecoveryEnabled(false);
    }

    @AfterAll
    static void close() {
        if (rabbit != null) rabbit.stop();
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void isolateBrokerDeliveries() throws Exception {
        try (var connection = broker.newConnection(); var channel = connection.createChannel()) {
            channel.queuePurge(InboxEventValidator.QUEUE);
        }
    }

    @Test
    void beforeManifest() throws Exception {
        UUID section = UUID.randomUUID(), term = UUID.randomUUID();
        var event = sectionEvent(section, term, 2, 40);
        deliver(event);
        assertEquals("APPLIED", outcome(event));
        assertEquals(0, count("SELECT count(*) FROM enrollment_terms WHERE term_id=?", term));
        assertProjection(event);
        assertEquals(List.of("0:2:07:00:00:09:00:00", "1:5:10:00:00:11:00:00"), jdbc.queryForList("""
                SELECT concat(slot_index,':',day_of_week,':',start_time,':',end_time)
                FROM catalog_schedule_projection WHERE section_id=? ORDER BY slot_index
                """, String.class, section));
        assertEquals(0, count("SELECT used_seats FROM seat_ledger WHERE section_id=?", section));
    }

    @Test
    void duplicateDoesNotResetSeats() throws Exception {
        UUID section = UUID.randomUUID(), term = UUID.randomUUID();
        var first = sectionEvent(section, term, 2, 40);
        var equal = sectionEvent(section, term, 2, 40);
        var stale = sectionEvent(section, term, 1, 35);
        var malformedStale = sectionEvent(section, term, 1, 35);
        ((ObjectNode) malformedStale.required("data")).put("snapshotHash", "0".repeat(64));
        deliver(first);
        seedActiveRegistration(first);
        var oldLedger = jdbc.queryForMap("SELECT * FROM seat_ledger WHERE section_id=?", section);
        deliver(first);
        deliver(equal);
        deliver(malformedStale);
        assertQuarantined(malformedStale, "SNAPSHOT_HASH_MISMATCH");
        deliver(stale);
        assertEquals("APPLIED", outcome(first));
        assertEquals("IGNORED_EQUAL", outcome(equal));
        assertEquals("IGNORED_STALE", outcome(stale));
        assertEquals(oldLedger, jdbc.queryForMap("SELECT * FROM seat_ledger WHERE section_id=?", section));
        assertEquals(1, count("SELECT used_seats FROM seat_ledger WHERE section_id=?", section));
        assertProjection(first);
    }

    @Test
    void wrongHashQuarantine() throws Exception {
        UUID section = UUID.randomUUID(), term = UUID.randomUUID();
        var event = sectionEvent(section, term, 2, 40);
        ((ObjectNode) event.required("data")).put("snapshotHash", "0".repeat(64));
        deliver(event);
        assertQuarantined(event, "SNAPSHOT_HASH_MISMATCH");
        assertEquals(0, count("SELECT count(*) FROM catalog_projection WHERE section_id=?", section));
        assertEquals(0, count("SELECT count(*) FROM catalog_schedule_projection WHERE section_id=?", section));
        assertEquals(0, count("SELECT count(*) FROM seat_ledger WHERE section_id=?", section));
    }

    @Test
    void invalidSchemaIsQuarantinedBeforeApplyingSnapshot() throws Exception {
        UUID section = UUID.randomUUID();
        var event = sectionEvent(section, UUID.randomUUID(), 2, 0);
        deliver(event);
        assertQuarantined(event, "INVALID_EVENT_SCHEMA");
        assertEquals(0, count("SELECT count(*) FROM catalog_projection WHERE section_id=?", section));
    }

    @Test
    void immutableConflict() throws Exception {
        UUID section = UUID.randomUUID(), term = UUID.randomUUID();
        var first = sectionEvent(section, term, 2, 40);
        var equalConflict = sectionEvent(section, term, 2, 41);
        var newer = sectionEvent(section, term, 3, 42);
        var sameIdConflict = sectionEvent(section, term, 2, 43);
        sameIdConflict.set("eventId", first.required("eventId"));
        deliver(first);
        deliver(equalConflict);
        deliver(equalConflict);
        assertQuarantined(equalConflict, "AGGREGATE_VERSION_CONFLICT");
        assertEquals(1, count("""
                SELECT count(*) FROM integrity_blocks WHERE scope='SECTION' AND resource_id=? AND term_id=?
                  AND resolved_at IS NULL AND evidence->>'eventId'=?
                """, section, term, equalConflict.required("eventId").asString()));
        deliver(newer);
        assertQuarantined(newer, "IMMUTABLE_SNAPSHOT_CONFLICT");
        deliver(sameIdConflict);
        assertEquals(1, count("SELECT count(*) FROM dead_messages WHERE event_id=? AND error_code='EVENT_ID_CONFLICT'",
                eventId(first)));
        assertEquals("APPLIED", outcome(first));
        assertProjection(first);
        assertEquals(2, count("SELECT count(*) FROM catalog_schedule_projection WHERE section_id=?", section));
        assertEquals(40, count("SELECT capacity FROM seat_ledger WHERE section_id=?", section));
    }

    @Test
    void concurrentDeliveriesApplyOneProjection() throws Exception {
        UUID section = UUID.randomUUID(), term = UUID.randomUUID();
        var first = sectionEvent(section, term, 2, 40);
        var equal = sectionEvent(section, term, 2, 40);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var handler = sectionHandler();
        var metrics = new SimpleMeterRegistry();
        var holding = new InboxListener(processor(event -> {
            handler.apply(event);
            entered.countDown();
            await(release);
        }, metrics), metrics);
        try (var connection = broker.newConnection(); var firstChannel = connection.createChannel();
                var secondChannel = connection.createChannel(); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Message firstDelivery = publishAndGet(firstChannel, first, SECTION_ROUTE);
            Message equalDelivery = publishAndGet(secondChannel, equal, SECTION_ROUTE);
            var applying = executor.submit(() -> { holding.onMessage(firstDelivery, firstChannel); return null; });
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var next = executor.submit(() -> { listener().onMessage(equalDelivery, secondChannel); return null; });
                awaitAdvisoryWaiter();
                assertNull(outcome(first));
                release.countDown();
                applying.get(5, TimeUnit.SECONDS);
                next.get(5, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }
        assertEquals("APPLIED", outcome(first));
        assertEquals("IGNORED_EQUAL", outcome(equal));
        assertProjection(first);
        assertEquals(2, count("SELECT count(*) FROM catalog_schedule_projection WHERE section_id=?", section));
        assertEquals(1, count("SELECT count(*) FROM seat_ledger WHERE section_id=?", section));
    }

    @Test
    void projectionAndInboxRollBackTogether() throws Exception {
        UUID section = UUID.randomUUID(), term = UUID.randomUUID();
        var event = sectionEvent(section, term, 2, 40);
        try (var connection = broker.newConnection()) {
            try (var channel = connection.createChannel()) {
                Message delivery = publishAndGet(channel, event, SECTION_ROUTE);
                var handler = sectionHandler();
                var failing = processor(received -> {
                    handler.apply(received);
                    assertEquals("APPLIED", outcome(event));
                    assertProjection(event);
                    throw new IllegalStateException("Injected failure after writing projection");
                }, new SimpleMeterRegistry());
                assertThrows(IllegalStateException.class, () -> failing.process(delivery));
                assertNull(outcome(event));
                assertEquals(0, count("SELECT count(*) FROM catalog_projection WHERE section_id=?", section));
                assertEquals(0, count("SELECT count(*) FROM catalog_schedule_projection WHERE section_id=?", section));
                assertEquals(0, count("SELECT count(*) FROM seat_ledger WHERE section_id=?", section));
            }
            try (var replay = connection.createChannel()) {
                Message redelivery = get(replay);
                assertTrue(redelivery.getMessageProperties().isRedelivered());
                listener().onMessage(redelivery, replay);
            }
        }
        assertEquals("APPLIED", outcome(event));
        assertProjection(event);
    }

    @Test
    void sharedQueueNeedsEveryHandler() throws Exception {
        var configuration = new InboxConfiguration();
        var metrics = new SimpleMeterRegistry();
        assertThrows(IllegalStateException.class, () -> configuration.inboxContainer(dataSource, null,
                Map.of(SECTION, sectionHandler()), metrics));
        var prepared = (ObjectNode) JSON.readTree(Files.readAllBytes(
                ROOT.resolve("contracts/examples/term-registration-prepared-v1.json")));
        prepared.put("eventId", UUID.randomUUID().toString());
        var sectionOnly = processor(sectionHandler(), metrics);
        try (var connection = broker.newConnection()) {
            try (var channel = connection.createChannel()) {
                Message delivery = publishAndGet(channel, prepared, "university.catalog.term-prepared.v1");
                assertThrows(IllegalStateException.class, () -> sectionOnly.process(delivery));
                assertNull(outcome(prepared));
                assertEquals(0, count("SELECT count(*) FROM dead_messages WHERE event_id=?", eventId(prepared)));
            }
            try (var channel = connection.createChannel()) {
                Message delivery = get(channel);
                assertTrue(delivery.getMessageProperties().isRedelivered());
                channel.basicNack(delivery.getMessageProperties().getDeliveryTag(), false, false);
            }
        }
    }

    @Nested
    class RegistrationValidationIT {
        @Test
        void missingRowsUseDatabaseClockBeforeResourceMapping() throws Exception {
            var term = UUID.randomUUID();
            var section = UUID.randomUUID();
            deliver(sectionEvent(section, term, 2, 40));
            var repository = new TermOpenRepository(jdbc);
            var decision = new RegistrationDecision(repository);
            var transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));

            transaction.executeWithoutResult(status -> {
                UUID projected = jdbc.queryForObject("SELECT term_id FROM catalog_projection WHERE section_id=?",
                        UUID.class, section);
                boolean termPresent = Boolean.TRUE.equals(jdbc.queryForObject(
                        "SELECT EXISTS (SELECT FROM enrollment_terms WHERE term_id=?)", Boolean.class, term));
                assertFalse(termPresent);
                var active = new Evidence(UUID.randomUUID(), 1, repository.clock().toInstant(), System.nanoTime());
                var expired = new Evidence(active.studentId(), 1, active.checkedAt().minusSeconds(6), System.nanoTime());
                assertEquals(Failure.SECTION_NOT_READY, assertThrows(Rejected.class,
                        () -> decision.requireResources(term, projected, termPresent, active)).failure());
                assertEquals(Failure.RESOURCE_NOT_FOUND, assertThrows(Rejected.class,
                        () -> decision.requireResources(UUID.randomUUID(), projected, false, active)).failure());
                assertEquals(Failure.RESOURCE_NOT_FOUND, assertThrows(Rejected.class,
                        () -> decision.requireResources(UUID.randomUUID(), null, false, active)).failure());
                assertEquals(Failure.ELIGIBILITY_EXPIRED, assertThrows(Rejected.class,
                        () -> decision.requireResources(term, projected, termPresent, expired)).failure());
                assertEquals(Failure.ELIGIBILITY_EXPIRED, assertThrows(Rejected.class,
                        () -> decision.requireResources(UUID.randomUUID(), null, false, expired)).failure());
            });
            assertNull(termStatus(term));
            assertEquals(0, count("SELECT count(*) FROM registrations WHERE section_id=?", section));
            assertEquals(0, count("SELECT used_seats FROM seat_ledger WHERE section_id=?", section));
        }

        @Test
        void evidenceExpiresAfterWaitingOnRealTermLock() throws Exception {
            validateAfterTermLockWait(true);
        }

        @Test
        void freshEvidenceReachesWindowValidationAfterTermLockWait() throws Exception {
            validateAfterTermLockWait(false);
        }

        private void validateAfterTermLockWait(boolean expire) throws Exception {
            UUID term = UUID.randomUUID();
            var published = sectionEvent(UUID.randomUUID(), term, 2, 40);
            var prepared = preparedEvent(term, published);
            deliverReadiness(prepared);
            deliverReadiness(published);
            assertEquals("READY", termStatus(term));
            var repository = new TermOpenRepository(jdbc);
            var decision = new RegistrationDecision(repository);
            var transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
            var backend = new ArrayBlockingQueue<Integer>(1);
            var bounds = new ArrayBlockingQueue<Instant>(1);

            try (var worker = Executors.newSingleThreadExecutor();
                 var blocker = dataSource.getConnection()) {
                blocker.setAutoCommit(false);
                try (var lock = blocker.prepareStatement("SELECT term_id FROM enrollment_terms WHERE term_id=? FOR UPDATE")) {
                    lock.setObject(1, term);
                    assertTrue(lock.executeQuery().next());
                }
                var checked = repository.clock().toInstant().minusMillis(expire ? 4500 : 0);
                var evidence = new Evidence(UUID.randomUUID(), 1, checked, System.nanoTime());
                var outcome = worker.submit(() -> assertThrows(Rejected.class, () -> transaction.executeWithoutResult(status -> {
                    repository.boundWaits();
                    bounds.add(repository.clock().toInstant());
                    backend.add(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    jdbc.queryForObject("SELECT term_id FROM enrollment_terms WHERE term_id=? FOR SHARE", UUID.class, term);
                    var state = jdbc.queryForObject("""
                            SELECT lifecycle_status, registration_open_at, registration_close_at
                            FROM enrollment_terms WHERE term_id=?
                            """, (row, index) -> new RegistrationValidation.TermState(row.getString(1),
                            row.getObject(2, java.time.OffsetDateTime.class).toInstant(),
                            row.getObject(3, java.time.OffsetDateTime.class).toInstant()), term);
                    decision.validateLocked(evidence, state,
                            new RegistrationValidation.LockedSection(true, false, false, List.of(), List.of(), 0, 3, true));
                })).failure());
                try {
                    var pid = backend.poll(2, TimeUnit.SECONDS);
                    assertNotNull(pid);
                    var beforeLock = bounds.remove();
                    RegistrationValidation.requireFresh(evidence, beforeLock, System.nanoTime());
                    var observeUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
                    while (count("SELECT cardinality(pg_blocking_pids(?))", pid) == 0) {
                        assertTrue(System.nanoTime() < observeUntil, "Expected enrollment term row lock wait");
                        Thread.sleep(5);
                    }
                    if (expire) {
                        while (!repository.clock().toInstant().isAfter(checked.plusSeconds(5))) Thread.sleep(5);
                    }
                } finally {
                    blocker.rollback();
                }
                var close = Instant.parse(prepared.required("data").required("registrationCloseAt").asString());
                Failure lifecycleError = repository.clock().toInstant().isBefore(close)
                        ? Failure.REGISTRATION_NOT_OPEN : Failure.REGISTRATION_CLOSED;
                assertEquals(expire ? Failure.ELIGIBILITY_EXPIRED : lifecycleError, outcome.get(3, TimeUnit.SECONDS));
            }
            assertEquals(0, count("SELECT count(*) FROM registrations WHERE term_id=?", term));
        }
    }

    @Nested
    @Timeout(30)
    class ReadinessIT {
        @Test
        void manifestFirst() throws Exception {
            UUID term = UUID.randomUUID();
            var section = sectionEvent(UUID.randomUUID(), term, 2, 40);
            var prepared = preparedEvent(term, section);
            deliver(prepared);
            assertEquals("PREPARING", termStatus(term));
            assertEquals("APPLIED", outcome(prepared));
            assertEquals(1, count("SELECT count(*) FROM term_manifest_sections WHERE term_id=?", term));
            deliver(section);
            assertReady(term, section);
        }

        @Test
        void snapshotFirst() throws Exception {
            UUID term = UUID.randomUUID();
            var section = sectionEvent(UUID.randomUUID(), term, 2, 40);
            deliver(section);
            assertNull(termStatus(term));
            var prepared = preparedEvent(term, section);
            deliver(prepared);
            assertReady(term, prepared);
        }

        @Test
        void parallelLastSnapshotAndManifest() throws Exception {
            UUID term = UUID.randomUUID();
            var section = sectionEvent(UUID.randomUUID(), term, 2, 40);
            var prepared = preparedEvent(term, section);
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var metrics = new SimpleMeterRegistry();
            var handlers = readinessHandlers();
            var held = new InboxProcessor(jdbc, new JdbcTransactionManager(dataSource), new InboxEventValidator(),
                    Map.of(SECTION, handlers.get(SECTION), PREPARED, event -> {
                        handlers.get(PREPARED).apply(event);
                        entered.countDown();
                        await(release);
                    }), metrics);
            try (var connection = broker.newConnection(); var first = connection.createChannel();
                    var second = connection.createChannel(); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                Message manifestDelivery = publishAndGet(first, prepared, PREPARED_ROUTE);
                Message sectionDelivery = publishAndGet(second, section, SECTION_ROUTE);
                var firstResult = executor.submit(() -> {
                    new InboxListener(held, metrics).onMessage(manifestDelivery, first);
                    return null;
                });
                try {
                    assertTrue(entered.await(5, TimeUnit.SECONDS));
                    var secondResult = executor.submit(() -> {
                        new InboxListener(readinessProcessor(metrics), metrics).onMessage(sectionDelivery, second);
                        return null;
                    });
                    awaitAdvisoryWaiter();
                    assertNull(termStatus(term));
                    release.countDown();
                    firstResult.get(5, TimeUnit.SECONDS);
                    secondResult.get(5, TimeUnit.SECONDS);
                } finally {
                    release.countDown();
                }
            }
            assertReady(term, section);
        }

        @Test
        void missingSectionBlocks() throws Exception {
            UUID term = UUID.randomUUID();
            var first = sectionEvent(UUID.randomUUID(), term, 2, 40);
            var last = sectionEvent(UUID.randomUUID(), term, 2, 40);
            deliver(preparedEvent(term, first, last));
            deliver(first);
            assertEquals("PREPARING", termStatus(term));
            assertEquals(0, readyEvents(term));
            deliver(last);
            assertReady(term, last);
        }

        @Test
        void missingFeeBlocks() throws Exception {
            UUID term = UUID.randomUUID();
            var section = sectionEvent(UUID.randomUUID(), term, 2, 40);
            var prepared = preparedEvent(term, section);
            ((ObjectNode) prepared.required("data")).remove("feePolicy");
            deliver(prepared);
            assertQuarantined(prepared, "INVALID_EVENT_SCHEMA");
            deliver(section);
            assertNull(termStatus(term));
            assertEquals(0, readyEvents(term));
            var withFee = preparedEvent(term, section);
            deliver(withFee);
            assertReady(term, withFee);
        }

        @Test
        void unexpectedSectionQuarantine() throws Exception {
            for (boolean manifestFirst : List.of(true, false)) {
                UUID term = UUID.randomUUID(), unexpectedId = UUID.randomUUID();
                var expected = sectionEvent(UUID.randomUUID(), term, 2, 40);
                var unexpected = sectionEvent(unexpectedId, term, 2, 40);
                var prepared = preparedEvent(term, expected);
                if (manifestFirst) deliver(prepared);
                deliver(unexpected);
                if (!manifestFirst) deliver(prepared);
                assertEquals(1, count("SELECT count(*) FROM dead_messages WHERE event_id=?", eventId(unexpected)));
                assertEquals(1, count("""
                        SELECT count(*) FROM integrity_blocks WHERE term_id=? AND resource_id=? AND resolved_at IS NULL
                        """, term, unexpectedId));
                assertEquals("APPLIED", outcome(prepared));
                deliver(expected);
                assertEquals("PREPARING", termStatus(term));
                assertEquals(0, readyEvents(term));
            }
        }

        @Test
        void parallelUnexpectedSectionBlocksReady() throws Exception {
            UUID term = UUID.randomUUID();
            var expected = sectionEvent(UUID.randomUUID(), term, 2, 40);
            var unexpected = sectionEvent(UUID.randomUUID(), term, 2, 40);
            deliver(preparedEvent(term, expected));
            var rejected = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var handler = sectionHandler();
            var held = new InboxHandler() {
                @Override
                public void apply(InboxEvent event) {
                    handler.apply(event);
                }

                @Override
                public Runnable prepare(InboxEvent event) {
                    try {
                        return handler.prepare(event);
                    } catch (Rejected conflict) {
                        rejected.countDown();
                        await(release);
                        throw conflict;
                    }
                }

                @Override
                public void recordRejectionUnderTermLock(InboxEvent event, String reason) {
                    handler.recordRejectionUnderTermLock(event, reason);
                }
            };
            var metrics = new SimpleMeterRegistry();
            var holding = new InboxListener(processor(held, metrics), metrics);
            try (var connection = broker.newConnection(); var first = connection.createChannel();
                    var second = connection.createChannel(); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                Message conflictingDelivery = publishAndGet(first, unexpected, SECTION_ROUTE);
                Message expectedDelivery = publishAndGet(second, expected, SECTION_ROUTE);
                var conflict = executor.submit(() -> { holding.onMessage(conflictingDelivery, first); return null; });
                try {
                    assertTrue(rejected.await(5, TimeUnit.SECONDS));
                    var accepted = executor.submit(() -> {
                        new InboxListener(readinessProcessor(metrics), metrics).onMessage(expectedDelivery, second);
                        return null;
                    });
                    awaitAdvisoryWaiter();
                    release.countDown();
                    conflict.get(5, TimeUnit.SECONDS);
                    accepted.get(5, TimeUnit.SECONDS);
                } finally {
                    release.countDown();
                }
            }
            assertQuarantined(unexpected, "UNEXPECTED_MANIFEST_SECTION");
            assertEquals("APPLIED", outcome(expected));
            assertEquals("PREPARING", termStatus(term));
            assertEquals(0, readyEvents(term));
        }

        @Test
        void readyEventOnce() throws Exception {
            UUID term = UUID.randomUUID();
            var section = sectionEvent(UUID.randomUUID(), term, 2, 40);
            var prepared = preparedEvent(term, section);
            deliver(section);
            deliver(prepared);
            deliver(prepared);
            var equal = prepared.deepCopy();
            equal.put("eventId", UUID.randomUUID().toString());
            deliver(equal);
            assertEquals("IGNORED_EQUAL", outcome(equal));
            var stale = equal.deepCopy();
            stale.put("eventId", UUID.randomUUID().toString());
            stale.put("aggregateVersion", 2);
            deliver(stale);
            assertEquals("IGNORED_STALE", outcome(stale));
            var newer = equal.deepCopy();
            newer.put("eventId", UUID.randomUUID().toString());
            newer.put("aggregateVersion", 4);
            ((ObjectNode) newer.required("data").required("feePolicy")).put("version", 3);
            deliver(newer);
            assertNull(outcome(newer));
            assertEquals(1, count("SELECT count(*) FROM dead_messages WHERE event_id=?", eventId(newer)));
            assertReady(term, prepared);
        }

        @Test
        void wrongManifestHashBlocks() throws Exception {
            UUID term = UUID.randomUUID();
            var section = sectionEvent(UUID.randomUUID(), term, 2, 40);
            var prepared = preparedEvent(term, section);
            ((ObjectNode) prepared.required("data")).put("manifestHash", "0".repeat(64));
            deliver(section);
            deliver(prepared);
            assertQuarantined(prepared, "MANIFEST_HASH_MISMATCH");
            assertNull(termStatus(term));
            assertEquals(0, readyEvents(term));
        }

        @Test
        void semanticManifestValidation() throws Exception {
            UUID term = UUID.randomUUID(), section = UUID.randomUUID();
            var snapshot = sectionEvent(section, term, 2, 40);
            var duplicateSection = preparedEvent(term, snapshot, sectionEvent(section, term, 3, 40));
            deliver(duplicateSection);
            assertQuarantined(duplicateSection, "DUPLICATE_MANIFEST_SECTION");
            var invalidWindow = preparedEvent(term, snapshot);
            var data = (ObjectNode) invalidWindow.required("data");
            data.set("registrationOpenAt", data.required("registrationCloseAt"));
            deliver(invalidWindow);
            assertQuarantined(invalidWindow, "INVALID_MANIFEST_WINDOW");
            assertNull(termStatus(term));
        }

        @Test
        void listenerStartsWithBothHandlers() throws Exception {
            UUID term = UUID.randomUUID();
            var section = sectionEvent(UUID.randomUUID(), term, 2, 40);
            var prepared = preparedEvent(term, section);
            var connections = new org.springframework.amqp.rabbit.connection.CachingConnectionFactory(broker);
            var listener = new InboxConfiguration().inboxContainer(dataSource, connections, readinessHandlers(),
                    new SimpleMeterRegistry());
            try (var connection = broker.newConnection(); var publishing = connection.createChannel()) {
                listener.afterPropertiesSet();
                listener.start();
                publish(publishing, prepared, PREPARED_ROUTE);
                publish(publishing, section, SECTION_ROUTE);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (!"READY".equals(termStatus(term)) && System.nanoTime() < deadline) Thread.sleep(20);
                assertReady(term, section);
            } finally {
                listener.stop();
                connections.destroy();
            }
            try (var connection = broker.newConnection(); var probe = connection.createChannel()) {
                assertNull(probe.basicGet(InboxEventValidator.QUEUE, false));
            }
        }

        @Test
        void expectedVersionAndHashMustBothMatch() throws Exception {
            for (boolean sameVersion : List.of(true, false)) {
                UUID term = UUID.randomUUID(), section = UUID.randomUUID();
                var expected = sectionEvent(section, term, 2, 40);
                var inconsistent = sectionEvent(section, term, sameVersion ? 2 : 3, sameVersion ? 41 : 40);
                deliver(preparedEvent(term, expected));
                deliver(inconsistent);
                assertNull(outcome(inconsistent));
                assertEquals(1, count("SELECT count(*) FROM dead_messages WHERE event_id=?", eventId(inconsistent)));
                assertEquals(0, count("SELECT count(*) FROM catalog_projection WHERE section_id=?", section));
                deliver(expected);
                assertEquals("PREPARING", termStatus(term));
                assertEquals(0, readyEvents(term));
            }
        }

        @Test
        void missingLedgerBlocks() throws Exception {
            UUID term = UUID.randomUUID(), section = UUID.randomUUID();
            var published = sectionEvent(section, term, 2, 40);
            // Simulate a pre-existing partial projection while keeping the actual database constraints enabled.
            var data = published.required("data");
            jdbc.update("""
                    INSERT INTO catalog_projection (section_id,term_id,course_id,section_code,course_code,course_name,
                        credits,capacity,snapshot_version,snapshot_hash,published_at)
                    VALUES (?,?,?,?,?,?,3,40,2,?,CAST(? AS timestamptz))
                    """, section, term, UUID.fromString(data.required("courseId").asString()), "DBI101-01", "DBI101",
                    "Database Systems", data.required("snapshotHash").asString(), data.required("publishedAt").asString());
            jdbc.update("""
                    INSERT INTO catalog_schedule_projection (section_id,slot_index,day_of_week,start_time,end_time)
                    VALUES (?,0,2,time '07:00',time '09:00'), (?,1,5,time '10:00',time '11:00')
                    """, section, section);
            deliver(preparedEvent(term, published));
            assertEquals("PREPARING", termStatus(term));
            assertEquals(0, readyEvents(term));
        }

        @Test
        void readyOutboxFailureRollsBackManifestAndInbox() throws Exception {
            UUID term = UUID.randomUUID();
            var section = sectionEvent(UUID.randomUUID(), term, 2, 40);
            var prepared = preparedEvent(term, section);
            deliver(section);
            try (var connection = broker.newConnection(); var first = connection.createChannel();
                    var lock = dataSource.getConnection()) {
                lock.setAutoCommit(false);
                try (var statement = lock.createStatement()) {
                    statement.execute("LOCK TABLE outbox_events IN SHARE MODE");
                }
                try {
                    Message delivery = publishAndGet(first, prepared, PREPARED_ROUTE);
                    assertThrows(org.springframework.dao.DataAccessException.class,
                            () -> readinessProcessor(new SimpleMeterRegistry()).process(delivery));
                    assertNull(outcome(prepared));
                    assertNull(termStatus(term));
                    assertEquals(0, count("SELECT count(*) FROM term_manifest_sections WHERE term_id=?", term));
                    assertEquals(0, readyEvents(term));
                } finally {
                    lock.rollback();
                }
            }
            try (var connection = broker.newConnection(); var replay = connection.createChannel()) {
                Message redelivery = get(replay);
                assertTrue(redelivery.getMessageProperties().isRedelivered());
                var metrics = new SimpleMeterRegistry();
                new InboxListener(readinessProcessor(metrics), metrics).onMessage(redelivery, replay);
            }
            assertReady(term, prepared);
        }

        private void deliver(ObjectNode event) throws Exception {
            deliverReadiness(event);
        }
    }

    private static void deliverReadiness(ObjectNode event) throws Exception {
        String route = PREPARED.equals(event.required("eventType").asString()) ? PREPARED_ROUTE : SECTION_ROUTE;
        var metrics = new SimpleMeterRegistry();
        try (var connection = broker.newConnection()) {
            try (var channel = connection.createChannel()) {
                new InboxListener(readinessProcessor(metrics), metrics)
                        .onMessage(publishAndGet(channel, event, route), channel);
            }
            try (var probe = connection.createChannel()) {
                assertNull(probe.basicGet(InboxEventValidator.QUEUE, false));
            }
        }
    }

    @Test
    void retainsV1ReceiptAndRestrictsV2Inserts() {
        assertEquals(HASH, jdbc.queryForObject("SELECT payload_hash FROM inbox_events WHERE event_id=?",
                String.class, LEGACY));
        assertNull(jdbc.queryForObject("SELECT data_hash FROM inbox_events WHERE event_id=?",
                String.class, LEGACY));
        verifyState("23514", () -> jdbc.update("""
                INSERT INTO inbox_events (consumer_name,event_id,event_type,payload_hash,processed_at,outcome)
                VALUES (?,?, 'SectionPublished.v1', ?, clock_timestamp(),'APPLIED')
                """, InboxEventValidator.QUEUE, UUID.randomUUID(), HASH));
        verifyState("42501", () -> jdbc.update("UPDATE inbox_events SET outcome='IGNORED_STALE' WHERE event_id=?", LEGACY));
        verifyState("42501", () -> jdbc.update("DELETE FROM inbox_events WHERE event_id=?", LEGACY));
    }

    @Test
    void sectionAndManifestWaitForC03TermLockEvenBeforeTheTermExists() throws Exception {
        var section = message("section-published", "university.catalog.section-published.v1");
        var validator = new InboxEventValidator();
        UUID term = validator.read(section).termId();
        var prepared = message("term-registration-prepared", "university.catalog.term-prepared.v1");
        assertEquals(term, validator.read(prepared).termId());
        InboxHandler effect = event -> {
            assertEquals("APPLIED", jdbc.queryForObject("SELECT outcome FROM inbox_events WHERE event_id=?",
                    String.class, event.eventId()));
            jdbc.update("""
                    INSERT INTO audit_records(audit_id,actor_issuer,actor_subject,action,resource_id,correlation_id,outcome)
                    VALUES (?,'urn:sdu:test','fixture','TEST_EFFECT',?,?,'SUCCESS')
                    """, UUID.randomUUID(), event.aggregateId(), event.correlationId());
        };
        var processor = new InboxProcessor(jdbc, new JdbcTransactionManager(dataSource), validator, Map.of(
                "SectionPublished.v1", effect, "TermRegistrationPrepared.v1", effect), new SimpleMeterRegistry());
        try (var termLock = dataSource.getConnection(); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            termLock.setAutoCommit(false);
            try (var sql = termLock.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?,0))")) {
                sql.setString(1, term.toString());
                sql.executeQuery().close();
            }
            var pending = executor.submit(() -> processor.process(section));
            try {
                var deadline = java.time.Instant.now().plusMillis(800);
                boolean waiting;
                do {
                    waiting = jdbc.queryForObject("""
                            SELECT EXISTS (SELECT 1 FROM pg_locks WHERE locktype='advisory' AND NOT granted)
                            """, Boolean.class);
                    if (!waiting) Thread.sleep(10);
                } while (!waiting && java.time.Instant.now().isBefore(deadline));
                assertTrue(waiting, "Enrollment processor did not take the approved term advisory lock");
                assertFalse(pending.isDone());
            } finally {
                termLock.rollback();
            }
            pending.get(5, TimeUnit.SECONDS);
        }
        processor.process(prepared);
        processor.process(section);
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM audit_records WHERE action='TEST_EFFECT'",
                Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM enrollment_terms WHERE term_id=?", Integer.class, term));
    }

    private static Message message(String fixture, String route) throws Exception {
        var event = JSON.readTree(
                Files.readAllBytes(ROOT.resolve("contracts/examples/" + fixture + "-v1.json")));
        var properties = new MessageProperties();
        properties.setConsumerQueue(InboxEventValidator.QUEUE);
        properties.setReceivedRoutingKey(route);
        properties.setMessageId(event.required("eventId").asString());
        properties.setCorrelationId(event.required("correlationId").asString());
        properties.setType(event.required("eventType").asString());
        properties.setContentType("application/json");
        properties.setContentEncoding("UTF-8");
        return new Message(JSON.writeValueAsBytes(event), properties);
    }

    private static Map<String, InboxHandler> readinessHandlers() {
        var configuration = new InboxConfiguration();
        return Map.of(SECTION, sectionHandler(), PREPARED, configuration.termPreparedHandler(dataSource));
    }

    private static InboxProcessor readinessProcessor(SimpleMeterRegistry metrics) throws Exception {
        return new InboxProcessor(jdbc, new JdbcTransactionManager(dataSource), new InboxEventValidator(),
                readinessHandlers(), metrics);
    }

    private static ObjectNode preparedEvent(UUID term, ObjectNode... sections) throws Exception {
        var event = (ObjectNode) JSON.readTree(Files.readAllBytes(
                ROOT.resolve("contracts/examples/term-registration-prepared-v1.json")));
        event.put("eventId", UUID.randomUUID().toString());
        event.put("correlationId", UUID.randomUUID().toString());
        event.put("aggregateId", term.toString());
        var data = (ObjectNode) event.required("data");
        data.put("termId", term.toString());
        var expected = java.util.Arrays.stream(sections).map(section -> section.required("data")).map(snapshot ->
                new TreeMap<String, Object>(Map.of("sectionId", snapshot.required("sectionId").asString(),
                        "snapshotVersion", snapshot.required("snapshotVersion").asLong(),
                        "snapshotHash", snapshot.required("snapshotHash").asString())))
                .sorted(java.util.Comparator.comparing(row -> row.get("sectionId").toString())).toList();
        var canonical = new TreeMap<String, Object>(Map.of("termId", term.toString(), "manifestVersion", 1,
                "registrationOpenAt", data.required("registrationOpenAt").asString(),
                "registrationCloseAt", data.required("registrationCloseAt").asString(),
                "paymentDueAt", data.required("paymentDueAt").asString(), "expectedSections", expected));
        data.set("expectedSections", JSON.valueToTree(expected.reversed()));
        data.put("manifestHash", sha256(JSON.writeValueAsString(canonical)));
        return event;
    }

    private static String termStatus(UUID term) {
        return jdbc.queryForList("SELECT lifecycle_status FROM enrollment_terms WHERE term_id=?", String.class, term)
                .stream().findFirst().orElse(null);
    }

    private static int readyEvents(UUID term) {
        return count("SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='TermRegistrationReady.v1'",
                term);
    }

    private static void assertReady(UUID term, ObjectNode cause) throws Exception {
        assertEquals("READY", termStatus(term));
        assertEquals(2, count("SELECT lifecycle_version FROM enrollment_terms WHERE term_id=?", term));
        assertEquals(1, readyEvents(term));
        var row = jdbc.queryForMap("""
                SELECT payload::text AS body, payload_hash, routing_key, status, occurred_at FROM outbox_events
                WHERE aggregate_id=? AND event_type='TermRegistrationReady.v1'
                """, term);
        var event = JSON.readTree(row.get("body").toString());
        var envelopeFields = new TreeMap<String, JsonNode>();
        event.properties().forEach(field -> envelopeFields.put(field.getKey(), field.getValue()));
        var dataFields = new TreeMap<String, JsonNode>();
        event.required("data").properties().forEach(field -> dataFields.put(field.getKey(), field.getValue()));
        envelopeFields.put("data", JSON.valueToTree(dataFields));
        assertEquals(row.get("payload_hash"), sha256(JSON.writeValueAsString(envelopeFields)));
        var schema = JSON.readTree(Files.readAllBytes(ROOT.resolve("contracts/json-schema/term-registration-ready-v1.json")));
        assertTrue(InboxJsonContract.compile(schema).test(event));
        assertEquals(cause.required("eventId"), event.required("causationId"));
        assertEquals(cause.required("correlationId"), event.required("correlationId"));
        assertEquals("university.enrollment.term-ready.v1", row.get("routing_key"));
        assertEquals("PENDING", row.get("status"));
        assertEquals(event.required("occurredAt"), event.required("data").required("readyAt"));
        assertEquals(((java.sql.Timestamp) row.get("occurred_at")).toInstant(),
                java.time.Instant.parse(event.required("occurredAt").asString()));
        assertEquals(2, event.required("aggregateVersion").asLong());
        assertEquals(event.required("aggregateVersion"), event.required("data").required("termVersion"));
        assertEquals(term.toString(), event.required("data").required("termId").asString());
        assertEquals("APPLIED", outcome(cause));
    }

    private static ObjectNode sectionEvent(UUID section, UUID term, long version, int capacity) throws Exception {
        String snapshot = """
                {"capacity":%d,"courseCode":"DBI101","courseId":"40000000-0000-4000-8000-000000000001","courseName":"Database Systems","credits":3,"scheduleSlots":[{"dayOfWeek":2,"endTime":"09:00:00","startTime":"07:00:00"},{"dayOfWeek":5,"endTime":"11:00:00","startTime":"10:00:00"}],"sectionCode":"DBI101-01","sectionId":"%s","snapshotVersion":%d,"termId":"%s"}
                """.formatted(capacity, section, version, term).strip();
        var data = (ObjectNode) JSON.readTree(snapshot);
        var slots = (tools.jackson.databind.node.ArrayNode) data.required("scheduleSlots");
        slots.add(slots.remove(0));
        data.put("snapshotHash", sha256(snapshot));
        data.put("publishedAt", "2026-11-30T02:00:00Z");
        var event = (ObjectNode) JSON.readTree(Files.readAllBytes(ROOT.resolve("contracts/examples/section-published-v1.json")));
        event.put("eventId", UUID.randomUUID().toString());
        event.put("aggregateId", section.toString());
        event.put("aggregateVersion", version);
        event.set("data", data);
        return event;
    }

    private static String sha256(String canonical) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(UTF_8)));
    }

    private static InboxHandler sectionHandler() {
        return new InboxConfiguration().sectionPublishedHandler(dataSource);
    }

    private static InboxProcessor processor(InboxHandler handler, SimpleMeterRegistry metrics) throws Exception {
        return new InboxProcessor(jdbc, new JdbcTransactionManager(dataSource), new InboxEventValidator(),
                Map.of(SECTION, handler), metrics);
    }

    private static InboxListener listener() throws Exception {
        var metrics = new SimpleMeterRegistry();
        return new InboxListener(processor(sectionHandler(), metrics), metrics);
    }

    private static Message publishAndGet(Channel channel, ObjectNode event, String route) throws Exception {
        publish(channel, event, route);
        Message delivery = get(channel);
        assertEquals(event.required("eventId").asString(), delivery.getMessageProperties().getMessageId());
        return delivery;
    }

    private static void publish(Channel channel, ObjectNode event, String route) throws Exception {
        channel.confirmSelect();
        var props = new AMQP.BasicProperties.Builder().deliveryMode(2).contentType("application/json")
                .contentEncoding("UTF-8").messageId(event.required("eventId").asString())
                .correlationId(event.required("correlationId").asString()).type(event.required("eventType").asString())
                .build();
        channel.basicPublish("sdu.domain.events.v1", route, props, JSON.writeValueAsBytes(event));
        channel.waitForConfirmsOrDie(5000);
    }

    private static Message get(Channel channel) throws Exception {
        var received = channel.basicGet(InboxEventValidator.QUEUE, false);
        assertNotNull(received);
        var properties = new MessageProperties();
        var props = received.getProps();
        properties.setConsumerQueue(InboxEventValidator.QUEUE);
        properties.setReceivedRoutingKey(received.getEnvelope().getRoutingKey());
        properties.setDeliveryTag(received.getEnvelope().getDeliveryTag());
        properties.setRedelivered(received.getEnvelope().isRedeliver());
        properties.setMessageId(props.getMessageId());
        properties.setCorrelationId(props.getCorrelationId());
        properties.setType(props.getType());
        properties.setContentType(props.getContentType());
        properties.setContentEncoding(props.getContentEncoding());
        return new Message(received.getBody(), properties);
    }

    private static void deliver(ObjectNode event) throws Exception {
        try (var connection = broker.newConnection()) {
            try (var channel = connection.createChannel()) {
                listener().onMessage(publishAndGet(channel, event, SECTION_ROUTE), channel);
            }
            try (var probe = connection.createChannel()) {
                assertNull(probe.basicGet(InboxEventValidator.QUEUE, false), "Delivery was not ACKed");
            }
        }
    }

    private static int count(String sql, Object... values) {
        return jdbc.queryForObject(sql, Integer.class, values);
    }

    private static UUID eventId(ObjectNode event) {
        return UUID.fromString(event.required("eventId").asString());
    }

    private static String outcome(ObjectNode event) {
        return jdbc.queryForList("SELECT outcome FROM inbox_events WHERE event_id=?", String.class, eventId(event))
                .stream().findFirst().orElse(null);
    }

    private static void assertQuarantined(ObjectNode event, String reason) {
        assertNull(outcome(event));
        assertEquals(1, count("SELECT count(*) FROM dead_messages WHERE event_id=? AND error_code=?",
                eventId(event), reason));
    }

    private static void assertProjection(ObjectNode event) {
        var data = event.required("data");
        var row = jdbc.queryForMap("SELECT * FROM catalog_projection WHERE section_id=?",
                UUID.fromString(data.required("sectionId").asString()));
        assertEquals(Map.of("term_id", data.required("termId").asString(), "course_id", data.required("courseId").asString(),
                "section_code", "DBI101-01", "course_code", "DBI101", "course_name", "Database Systems", "credits", "3",
                "capacity", data.required("capacity").asString(), "snapshot_version", data.required("snapshotVersion").asString(),
                "snapshot_hash", data.required("snapshotHash").asString()),
                row.entrySet().stream().filter(column -> !List.of("section_id", "published_at").contains(column.getKey()))
                        .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, column -> column.getValue().toString())));
        assertEquals(java.time.Instant.parse(data.required("publishedAt").asString()),
                ((java.sql.Timestamp) row.get("published_at")).toInstant());
    }

    private static void seedActiveRegistration(ObjectNode event) throws Exception {
        var data = event.required("data");
        UUID term = UUID.fromString(data.required("termId").asString());
        UUID section = UUID.fromString(data.required("sectionId").asString());
        UUID student = UUID.randomUUID(), registration = UUID.randomUUID();
        String snapshotHash = data.required("snapshotHash").asString();
        var clock = jdbc.queryForObject("SELECT date_trunc('second',clock_timestamp())",
                (result, position) -> result.getObject(1, java.time.OffsetDateTime.class));
        var open = clock.minusHours(1);
        var close = clock.plusHours(1);
        var due = clock.plusDays(1);
        String manifestHash = sha256("""
                {"expectedSections":[{"sectionId":"%s","snapshotHash":"%s","snapshotVersion":2}],"manifestVersion":1,"paymentDueAt":"%s","registrationCloseAt":"%s","registrationOpenAt":"%s","termId":"%s"}
                """.formatted(section, snapshotHash, due.toInstant(), close.toInstant(), open.toInstant(), term).strip());
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(status -> {
            jdbc.update("""
                    INSERT INTO enrollment_terms (term_id,lifecycle_status,lifecycle_version,manifest_version,manifest_hash,
                        registration_open_at,registration_close_at,payment_due_at,fee_policy_id,unit_price_vnd,expected_section_count)
                    VALUES (?,'PREPARING',1,1,?,?,?,?,?,450000,1)
                    """, term, manifestHash, open, close, due, UUID.randomUUID());
            jdbc.update("INSERT INTO term_manifest_sections VALUES (?,?,2,?)", term, section, snapshotHash);
            jdbc.update("""
                    UPDATE enrollment_terms SET lifecycle_status='READY',lifecycle_version=2,ready_at=? WHERE term_id=?
                    """, clock, term);
            jdbc.update("""
                    UPDATE enrollment_terms SET lifecycle_status='OPEN',lifecycle_version=3,opened_at=? WHERE term_id=?
                    """, clock, term);
            jdbc.update("INSERT INTO student_term_state(student_id,term_id,credits) VALUES (?,?,3)", student, term);
            jdbc.update("""
                    INSERT INTO enrollment_pair_state(student_id,section_id,pair_version,desired_status,latest_registration_id)
                    VALUES (?,?,1,'ENROLLED',?)
                    """, student, section, registration);
            jdbc.update("""
                    INSERT INTO registrations (registration_id,student_id,term_id,section_id,course_id,course_code,credits,
                        status,version,enrollment_pair_version,student_status_version,eligibility_checked_at,registered_at)
                    SELECT ?,?,term_id,section_id,course_id,course_code,credits,'ACTIVE',1,1,1,?,?
                    FROM catalog_projection WHERE section_id=?
                    """, registration, student, clock, clock, section);
            jdbc.update("UPDATE seat_ledger SET used_seats=1,updated_at=? WHERE section_id=?", clock, section);
        });
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static void awaitAdvisoryWaiter() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(800);
        do {
            if (count("SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND NOT granted") > 0) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail("Concurrent delivery did not wait for the term advisory lock");
    }

    private static void verifyState(String state, org.junit.jupiter.api.function.Executable sql) {
        var denied = assertThrows(org.springframework.dao.DataAccessException.class, sql);
        assertEquals(state, ((java.sql.SQLException) denied.getMostSpecificCause()).getSQLState());
    }
}
