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
import java.time.OffsetDateTime;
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
import org.springframework.transaction.support.DefaultTransactionStatus;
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
import vn.sdu.enrollment.application.RegistrationDeadline;
import vn.sdu.enrollment.application.RegistrationIdempotency;
import vn.sdu.enrollment.application.RegistrationCommand;
import vn.sdu.enrollment.application.RegistrationCancellation;
import vn.sdu.enrollment.application.EnrollmentReads;
import vn.sdu.enrollment.application.CounterIntegrityChecker;
import vn.sdu.enrollment.adapters.persistence.EnrollmentReadRepository;
import vn.sdu.enrollment.adapters.persistence.EnrollmentIntegrityRepository;
import vn.sdu.enrollment.application.TermCloseService;
import vn.sdu.enrollment.application.TermOpenService;
import vn.sdu.enrollment.adapters.persistence.RegistrationIdempotencyRepository;
import vn.sdu.enrollment.adapters.persistence.RegistrationJdbc;
import vn.sdu.enrollment.adapters.persistence.RegistrationRepository;
import vn.sdu.enrollment.application.RegistrationValidation;
import vn.sdu.enrollment.application.RegistrationValidation.Evidence;
import vn.sdu.enrollment.application.RegistrationValidation.Failure;
import vn.sdu.enrollment.application.RegistrationValidation.Rejected;

import static java.nio.charset.StandardCharsets.UTF_8;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class EnrollmentInboxIT {
    @Test
    void pooledRegistrationConnectionIsReusableAfterRollbackAndExhaustion() throws Exception {
        var config = new com.zaxxer.hikari.HikariConfig();
        config.setJdbcUrl(dataSource.getUrl());
        config.setUsername(dataSource.getUsername());
        config.setPassword(dataSource.getPassword());
        config.setMaximumPoolSize(1);
        config.setConnectionTimeout(1_000);
        var pool = new com.zaxxer.hikari.HikariDataSource(config);
        try (pool) {
            var pooledJdbc = new RegistrationJdbc(pool);
            var tx = new org.springframework.transaction.support.TransactionTemplate(
                    new org.springframework.jdbc.support.JdbcTransactionManager(pool));
            tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
            var plain = new JdbcTemplate(pool);
            Integer process = plain.queryForObject("select pg_backend_pid()", Integer.class);
            String lock = plain.queryForObject("show lock_timeout", String.class);
            String statement = plain.queryForObject("show statement_timeout", String.class);
            var failure = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                    () -> RegistrationJdbc.within(vn.sdu.enrollment.application.RegistrationDeadline.start(),
                        () -> tx.execute(status -> {
                            assertEquals(process, pooledJdbc.queryForObject("select pg_backend_pid()", Integer.class));
                            assertEquals("repeatable read",
                                    pooledJdbc.queryForObject("show transaction_isolation", String.class));
                            org.junit.jupiter.api.Assertions.assertNotEquals(lock,
                                    pooledJdbc.queryForObject("show lock_timeout", String.class));
                            throw new IllegalStateException("force rollback");
                        })));
            assertEquals("force rollback", failure.getMessage());
            assertEquals(process, plain.queryForObject("select pg_backend_pid()", Integer.class));
            assertEquals(lock, plain.queryForObject("show lock_timeout", String.class));
            assertEquals(statement, plain.queryForObject("show statement_timeout", String.class));
            assertEquals("read committed", plain.queryForObject("show transaction_isolation", String.class));
            RegistrationJdbc.within(vn.sdu.enrollment.application.RegistrationDeadline.start(), () -> {
                for (int attempt = 0; attempt < 2; attempt++) {
                    tx.executeWithoutResult(status -> {
                        assertEquals(process, pooledJdbc.queryForObject("select pg_backend_pid()", Integer.class));
                        assertEquals("1s", plain.queryForObject("show lock_timeout", String.class));
                        assertEquals("3s", plain.queryForObject("show statement_timeout", String.class));
                        status.setRollbackOnly();
                    });
                }
                return null;
            });
            assertEquals(lock, plain.queryForObject("show lock_timeout", String.class));
            assertEquals(statement, plain.queryForObject("show statement_timeout", String.class));
            try (var held = pool.getConnection()) {
                org.junit.jupiter.api.Assertions.assertTrue(held.getAutoCommit());
                org.junit.jupiter.api.Assertions.assertFalse(held.isReadOnly());
                org.junit.jupiter.api.Assertions.assertThrows(java.sql.SQLTransientConnectionException.class,
                        pool::getConnection);
            }
            assertEquals(process, plain.queryForObject("select pg_backend_pid()", Integer.class));
        }
        org.junit.jupiter.api.Assertions.assertThrows(java.sql.SQLException.class, pool::getConnection);
    }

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
                .withCommand("postgres", "-c", "max_connections=180")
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
        jdbc = new RegistrationJdbc(dataSource);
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
    class IdempotencyIT {
        private RegistrationIdempotency service() {
            return new RegistrationIdempotency(new RegistrationIdempotencyRepository(jdbc),
                    new JdbcTransactionManager(dataSource), new SimpleMeterRegistry());
        }

        @Test
        void concurrentSameKey() throws Exception {
            var test = fixture();
            var written = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var secondPreflight = new CountDownLatch(1);
            try (var workers = Executors.newFixedThreadPool(2)) {
                var first = workers.submit(() -> run(test.request(), () -> {
                    var response = effect(test);
                    written.countDown();
                    await(release);
                    return response;
                }));
                try {
                    await(written);
                    var second = workers.submit(() -> service().execute(test.request(), RegistrationDeadline.start(),
                            () -> { secondPreflight.countDown(); return true; },
                            ignored -> fail("A competing claim performed another effect"), response -> {}));
                    await(secondPreflight);
                    long waitUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(750);
                    while (count("SELECT count(*) FROM pg_locks WHERE locktype='transactionid' AND NOT granted") == 0) {
                        assertTrue(System.nanoTime() < waitUntil, "Competing request must wait on the unique claim");
                        Thread.sleep(5);
                    }
                    release.countDown();
                    assertEquals(first.get(5, TimeUnit.SECONDS).response(), second.get(5, TimeUnit.SECONDS).response());
                    assertTrue(second.get().replay());
                } finally {
                    release.countDown();
                }
            }
            assertEquals(1, count("SELECT count(*) FROM registrations WHERE section_id=?", test.section()));
            assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE correlation_id=?", test.correlation()));
        }

        @Test
        void differentBody409() throws Exception {
            var test = fixture();
            run(test.request(), () -> effect(test));
            var reused = request(test.identity(), UUID.randomUUID());
            var rejected = assertThrows(Rejected.class, () -> service().execute(reused, RegistrationDeadline.start(),
                    () -> fail("Preflight was called for a committed conflict"),
                    ignored -> fail("Conflict ran a business mutation"), response -> {}));
            assertEquals(Failure.IDEMPOTENCY_KEY_REUSED, rejected.failure());
        }

        @Test
        void rollbackClaimReleases() throws Exception {
            var test = fixture();
            assertThrows(IllegalStateException.class, () -> run(test.request(), () -> {
                effect(test);
                throw new IllegalStateException("Rollback after effect");
            }));
            assertEquals(0, count("SELECT count(*) FROM registrations WHERE section_id=?", test.section()));
            assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE correlation_id=?", test.correlation()));
            assertEquals(0, count("SELECT count(*) FROM idempotency_requests WHERE idempotency_key=?", test.identity().key()));
            assertFalse(run(test.request(), () -> effect(test)).replay());
        }

        @Test
        void noIncompleteCommit() throws Exception {
            var test = fixture();
            var repository = new RegistrationIdempotencyRepository(jdbc);
            var transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
            var failed = assertThrows(RuntimeException.class, () -> transaction.executeWithoutResult(status ->
                    assertNotNull(repository.claim(test.request()))));
            var sql = assertInstanceOf(java.sql.SQLException.class,
                    org.springframework.core.NestedExceptionUtils.getMostSpecificCause(failed));
            assertEquals("23514", sql.getSQLState());
            assertEquals(0, count("SELECT count(*) FROM idempotency_requests WHERE idempotency_key=?", test.identity().key()));
        }

        @Test
        void lostResponseOriginal() throws Exception {
            var test = fixture();
            var original = run(test.request(), () -> effect(test)).response();
            var stored = jdbc.queryForMap("""
                    SELECT resource_id, request_hash, response_status, response_body::text AS body,
                        response_headers->>'ETag' AS etag, expires_at >= i.created_at + interval '24 hours'
                        AND expires_at = t.registration_close_at + interval '7 days' AS retained
                    FROM idempotency_requests i JOIN registrations r ON r.registration_id=i.resource_id
                        JOIN enrollment_terms t ON t.term_id=r.term_id WHERE i.idempotency_key=?
                    """, test.identity().key());
            assertEquals(original.resourceId(), stored.get("resource_id"));
            assertEquals(test.request().hash(), stored.get("request_hash"));
            assertEquals(201, stored.get("response_status"));
            assertEquals(original.body(), JSON.readTree(stored.get("body").toString()));
            assertEquals(original.headers().get("ETag"), stored.get("etag"));
            assertEquals(true, stored.get("retained"));
            new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(status -> {
                jdbc.update("""
                        UPDATE registrations SET status='CANCELLED',version=2,cancelled_at=clock_timestamp(),
                            enrollment_pair_version=2 WHERE registration_id=?
                        """, original.resourceId());
                jdbc.update("UPDATE seat_ledger SET used_seats=0 WHERE section_id=?", test.section());
                jdbc.update("UPDATE student_term_state SET credits=0 WHERE term_id=?", test.term());
                jdbc.update("UPDATE enrollment_pair_state SET desired_status='UNENROLLED',pair_version=2 WHERE section_id=?",
                        test.section());
            });
            var replay = service().execute(test.request(), RegistrationDeadline.start(),
                    () -> fail("Committed replay called Student"), ignored -> fail("Committed replay attempted mutation"),
                    response -> fail("Committed replay attempted audit"));
            assertTrue(replay.replay());
            assertEquals(original, replay.response());
        }

        @Test
        void studentUnavailableRetryOldResult() throws Exception {
            var test = fixture();
            var original = run(test.request(), () -> effect(test)).response();
            var replay = service().execute(test.request(), RegistrationDeadline.start(),
                    () -> { throw Failure.STUDENT_SERVICE_UNAVAILABLE.reject(); },
                    ignored -> fail("Replayed mutation"), response -> fail("Replayed audit"));
            assertEquals(original, replay.response());
        }

        @Test
        void pendingClaimTimeout409() throws Exception {
            var test = fixture();
            var held = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            try (var worker = Executors.newSingleThreadExecutor()) {
                var owner = worker.submit(() -> run(test.request(), () -> {
                    held.countDown();
                    await(release);
                    return effect(test);
                }));
                try {
                    await(held);
                    var rejected = assertThrows(Rejected.class, () -> run(test.request(), () -> fail("Unbounded claim")));
                    assertEquals(Failure.REQUEST_IN_PROGRESS, rejected.failure());
                } finally {
                    release.countDown();
                }
                owner.get(5, TimeUnit.SECONDS);
            }
        }

        @Test
        void canonicalHashAndIdentityDimensions() throws Exception {
            var test = fixture();
            String expected = """
                    {"body":{"sectionId":"%s"},"method":"POST","path":"/api/v1/registrations"}""".formatted(test.section());
            assertEquals(sha256(expected), test.request().hash());
            run(test.request(), () -> effect(test));
            var id = test.identity();
            for (var different : List.of(new RegistrationIdempotency.Identity(id.issuer() + "/other", id.subject(), id.method(),
                    id.path(), id.key()), new RegistrationIdempotency.Identity(id.issuer(), id.subject() + "other",
                    id.method(), id.path(), id.key()), new RegistrationIdempotency.Identity(id.issuer(), id.subject(), "PUT",
                    id.path(), id.key()), new RegistrationIdempotency.Identity(id.issuer(), id.subject(), id.method(),
                    id.path() + "/other", id.key()), new RegistrationIdempotency.Identity(id.issuer(), id.subject(),
                    id.method(), id.path(), id.key() + "other"))) {
                assertTrue(new RegistrationIdempotencyRepository(jdbc).find(request(different, test.section())).isEmpty());
            }
        }

        private RegistrationIdempotency.Execution run(RegistrationIdempotency.Request request,
                java.util.function.Supplier<RegistrationIdempotency.Mutation> effect) {
            return service().execute(request, RegistrationDeadline.start(), () -> true, ignored -> effect.get(), response -> {});
        }

        private Scenario fixture() throws Exception {
            var term = UUID.randomUUID();
            var section = UUID.randomUUID();
            var event = sectionEvent(section, term, 2, 40);
            deliver(event);
            var identity = new RegistrationIdempotency.Identity("https://sdu.example/realms/sdu",
                    UUID.randomUUID().toString(), "POST", "/api/v1/registrations", UUID.randomUUID().toString());
            return new Scenario(term, section, UUID.randomUUID(), event, identity, request(identity, section));
        }

        private RegistrationIdempotency.Request request(RegistrationIdempotency.Identity identity, UUID section) {
            return RegistrationIdempotency.Request.create(identity, section);
        }

        private RegistrationIdempotency.Mutation effect(Scenario test) {
            try {
                seedActiveRegistration(test.event());
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
            var row = jdbc.queryForMap("SELECT * FROM registrations WHERE section_id=?", test.section());
            var registration = (UUID) row.get("registration_id");
            var registered = ((java.sql.Timestamp) row.get("registered_at")).toInstant();
            var close = jdbc.queryForObject("SELECT registration_close_at FROM enrollment_terms WHERE term_id=?",
                    (record, index) -> record.getObject(1, OffsetDateTime.class), test.term());
            var event = (ObjectNode) JSON.readTree(ROOT.resolve("contracts/examples/enrollment-created-v1.json").toFile());
            var eventId = UUID.randomUUID();
            event.put("eventId", eventId.toString()).put("correlationId", test.correlation().toString())
                    .put("aggregateId", registration.toString()).put("occurredAt", registered.toString());
            ((ObjectNode) event.required("data")).put("registrationId", registration.toString())
                    .put("studentId", row.get("student_id").toString()).put("sectionId", test.section().toString())
                    .put("termId", test.term().toString()).put("courseId", row.get("course_id").toString())
                    .put("courseCode", row.get("course_code").toString()).put("registeredAt", registered.toString());
            jdbc.update("""
                    INSERT INTO outbox_events(event_id,event_type,aggregate_type,aggregate_id,aggregate_version,routing_key,
                        correlation_id,payload,payload_hash,occurred_at,status,next_attempt_at)
                    VALUES (?,'EnrollmentCreated.v1','Registration',?,1,'university.enrollment.created.v1',
                        ?,CAST(? AS jsonb),?,?,'PENDING',?)
                    """, eventId, registration, test.correlation(), JSON.writeValueAsString(event),
                    InboxEventValidator.canonicalHash(event), registered.atOffset(java.time.ZoneOffset.UTC),
                    registered.atOffset(java.time.ZoneOffset.UTC));
            var body = JSON.createObjectNode().put("registrationId", registration.toString()).put("status", "ACTIVE");
            return new RegistrationIdempotency.Mutation(
                    new RegistrationIdempotency.Response(registration, 201, body, Map.of("ETag", "\"v1\"")), close);
        }

        private record Scenario(UUID term, UUID section, UUID correlation, ObjectNode event,
                                RegistrationIdempotency.Identity identity, RegistrationIdempotency.Request request) {}
    }

    @Nested
    @Timeout(45)
    class RegistrationIT {
        private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();

        @Nested
        class ConcurrencyFailureIT {
            @Test
            void deadlockRollback() throws Exception {
                var term = openTerm(List.of(candidate(UUID.randomUUID(), 3, 1, "09:00:00", "10:00:00")));
                var attempt = request(term.sections().getFirst(), UUID.randomUUID());
                var owner = new JdbcTemplate(new DriverManagerDataSource(dataSource.getUrl(), "enrollment_migration",
                        Files.readString(secrets.resolve("enrollment_migration"))));
                var admin = new DriverManagerDataSource(dataSource.getUrl(), postgres.getUsername(), postgres.getPassword());
                long heldByTest = 517081;
                long heldByCommand = 517082;
                owner.execute("""
                        CREATE FUNCTION registration_deadlock() RETURNS trigger LANGUAGE plpgsql AS $$
                        BEGIN
                            IF NEW.correlation_id = '%s'::uuid THEN
                                PERFORM pg_advisory_xact_lock(%s);
                                PERFORM pg_advisory_xact_lock(%s);
                            END IF;
                            RETURN NEW;
                        END $$;
                        """.formatted(attempt.correlation(), heldByCommand, heldByTest));
                try {
                    owner.execute("CREATE TRIGGER registration_deadlock AFTER INSERT ON outbox_events "
                            + "FOR EACH ROW EXECUTE FUNCTION registration_deadlock()");
                    new JdbcTemplate(admin).execute("ALTER ROLE enrollment_runtime SET deadlock_timeout = '600ms'");
                    try (var workers = Executors.newSingleThreadExecutor(); var blocker = admin.getConnection();
                         var sql = blocker.createStatement()) {
                        blocker.setAutoCommit(false);
                        sql.execute("SET LOCAL deadlock_timeout = '2s'");
                        sql.execute("SET LOCAL statement_timeout = '4s'");
                        sql.execute("SELECT pg_advisory_xact_lock(" + heldByTest + ")");
                        var preflightCalls = new java.util.concurrent.atomic.AtomicInteger();
                        var outcome = workers.submit(() -> command().register(attempt.idempotency(),
                                attempt.section().id(), attempt.correlation(), RegistrationDeadline.start(), () -> {
                                    preflightCalls.incrementAndGet();
                                    return new Evidence(attempt.student(), 1, databaseClock(), System.nanoTime());
                                }));
                        try {
                            long until = System.nanoTime() + Duration.ofSeconds(2).toNanos();
                            while (count("SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND objid=? AND NOT granted",
                                    heldByTest) == 0) {
                                assertTrue(System.nanoTime() < until, "Expected registration to wait in its outbox insert");
                                Thread.sleep(10);
                            }
                            sql.execute("SELECT pg_advisory_xact_lock(" + heldByCommand + ")");
                            assertEffects(attempt, 0);
                        } finally {
                            blocker.rollback();
                        }
                        assertEquals(201, outcome.get(4, TimeUnit.SECONDS).response().status());
                        assertEquals(1, preflightCalls.get());
                    }
                    assertEffects(attempt, 1);
                    assertEquals(1, count("SELECT used_seats FROM seat_ledger WHERE section_id=?", attempt.section().id()));
                    assertEquals(3, count("SELECT credits FROM student_term_state WHERE student_id=? AND term_id=?",
                            attempt.student(), term.id()));
                    assertEquals(1, count("SELECT count(*) FROM audit_records WHERE correlation_id=? AND outcome='SUCCESS'",
                            attempt.correlation()));
                    assertEquals(1, metrics.counter("sdu.enrollment.database.deadlocks").count());
                    assertEquals(0, metrics.counter("sdu.enrollment.database.lock.timeouts").count());
                } finally {
                    new JdbcTemplate(admin).execute("ALTER ROLE enrollment_runtime RESET deadlock_timeout");
                    owner.execute("DROP TRIGGER IF EXISTS registration_deadlock ON outbox_events");
                    owner.execute("DROP FUNCTION registration_deadlock()");
                }
            }

            @Test
            void lockTimeoutBounded() throws Exception {
                var term = openTerm(List.of(candidate(UUID.randomUUID(), 3, 1, "09:00:00", "10:00:00")));
                var attempt = request(term.sections().getFirst(), UUID.randomUUID());
                try (var blocker = dataSource.getConnection();
                     var lock = blocker.prepareStatement("SELECT section_id FROM seat_ledger WHERE section_id=? FOR UPDATE")) {
                    blocker.setAutoCommit(false);
                    lock.setObject(1, attempt.section().id());
                    assertTrue(lock.executeQuery().next());
                    var start = System.nanoTime();
                    var result = assertThrows(Rejected.class, () -> register(attempt));
                    var elapsed = Duration.ofNanos(System.nanoTime() - start);
                    assertEquals(Failure.CONCURRENT_UPDATE_RETRY, result.failure());
                    assertTrue(elapsed.compareTo(Duration.ofMillis(1900)) >= 0, elapsed::toString);
                    assertTrue(elapsed.compareTo(Duration.ofSeconds(5)) < 0, elapsed::toString);
                    assertEquals(2, metrics.counter("sdu.enrollment.database.lock.timeouts").count());
                    blocker.rollback();
                }
                assertEffects(attempt, 0);
                assertEquals(0, count("SELECT count(*) FROM student_term_state WHERE term_id=?", term.id()));
                assertEquals(0, count("SELECT used_seats FROM seat_ledger WHERE section_id=?", attempt.section().id()));
            }

            @Test
            void statementTimeoutBoundedByRemainingCommandTime() throws Exception {
                var term = openTerm(List.of(candidate(UUID.randomUUID(), 3, 1, "09:00:00", "10:00:00")));
                var attempt = request(term.sections().getFirst(), UUID.randomUUID());
                var owner = new JdbcTemplate(new DriverManagerDataSource(dataSource.getUrl(), "enrollment_migration",
                        Files.readString(secrets.resolve("enrollment_migration"))));
                owner.execute("""
                        CREATE FUNCTION registration_statement_timeout() RETURNS trigger LANGUAGE plpgsql AS $$
                        BEGIN
                            IF NEW.correlation_id = '%s'::uuid THEN PERFORM pg_sleep(4.5); END IF;
                            RETURN NEW;
                        END $$;
                        """.formatted(attempt.correlation()));
                try {
                    owner.execute("""
                            CREATE FUNCTION registration_consume_budget() RETURNS trigger LANGUAGE plpgsql AS $$
                            BEGIN
                                IF NEW.student_id = '%s'::uuid THEN PERFORM pg_sleep(0.6); END IF;
                                RETURN NEW;
                            END $$;
                            """.formatted(attempt.student()));
                    owner.execute("CREATE TRIGGER registration_consume_budget AFTER INSERT ON registrations "
                            + "FOR EACH ROW EXECUTE FUNCTION registration_consume_budget()");
                    owner.execute("CREATE TRIGGER registration_statement_timeout AFTER INSERT ON outbox_events "
                            + "FOR EACH ROW EXECUTE FUNCTION registration_statement_timeout()");
                    long started = System.nanoTime();
                    reject(attempt, Failure.CONCURRENT_UPDATE_RETRY);
                    var fullBudget = Duration.ofNanos(System.nanoTime() - started);
                    assertTrue(fullBudget.compareTo(Duration.ofMillis(3500)) >= 0, fullBudget::toString);
                    assertTrue(fullBudget.compareTo(Duration.ofMillis(4200)) < 0, fullBudget::toString);

                    long delayedStart = System.nanoTime();
                    var rejected = assertThrows(Rejected.class, () -> command().register(attempt.idempotency(),
                            attempt.section().id(), attempt.correlation(), RegistrationDeadline.start(), () -> {
                                java.util.concurrent.locks.LockSupport.parkNanos(Duration.ofMillis(3650).toNanos());
                                return new Evidence(attempt.student(), 1, databaseClock(), System.nanoTime());
                            }));
                    var shortenedBudget = Duration.ofNanos(System.nanoTime() - delayedStart);
                    assertEquals(Failure.CONCURRENT_UPDATE_RETRY, rejected.failure());
                    assertTrue(shortenedBudget.compareTo(Duration.ofMillis(4800)) >= 0, shortenedBudget::toString);
                    assertTrue(shortenedBudget.compareTo(Duration.ofMillis(5250)) < 0, shortenedBudget::toString);
                    assertEffects(attempt, 0);
                    assertEquals(0, count("SELECT count(*) FROM student_term_state WHERE term_id=?", term.id()));
                    assertEquals(0, metrics.counter("sdu.enrollment.database.lock.timeouts").count());
                    assertEquals(0, metrics.counter("sdu.enrollment.database.deadlocks").count());
                } finally {
                    owner.execute("DROP TRIGGER IF EXISTS registration_consume_budget ON registrations");
                    owner.execute("DROP FUNCTION IF EXISTS registration_consume_budget()");
                    owner.execute("DROP TRIGGER IF EXISTS registration_statement_timeout ON outbox_events");
                    owner.execute("DROP FUNCTION registration_statement_timeout()");
                }
            }

            @Test
            void expiredEligibilityNoRetry() throws Exception {
                var term = openTerm(List.of(candidate(UUID.randomUUID(), 3, 1, "09:00:00", "10:00:00")));
                var attempt = request(term.sections().getFirst(), UUID.randomUUID());
                try (var blocker = dataSource.getConnection();
                     var lock = blocker.prepareStatement("SELECT section_id FROM seat_ledger WHERE section_id=? FOR UPDATE")) {
                    blocker.setAutoCommit(false);
                    lock.setObject(1, attempt.section().id());
                    assertTrue(lock.executeQuery().next());
                    var result = assertThrows(Rejected.class, () -> command().register(attempt.idempotency(),
                            attempt.section().id(), attempt.correlation(), RegistrationDeadline.start(),
                            () -> new Evidence(attempt.student(), 1, databaseClock().minusMillis(4200), System.nanoTime())));
                    assertEquals(Failure.ELIGIBILITY_EXPIRED, result.failure());
                    assertEquals(1, metrics.counter("sdu.enrollment.database.lock.timeouts").count());
                    blocker.rollback();
                }
                assertEffects(attempt, 0);
                assertEquals(0, count("SELECT count(*) FROM student_term_state WHERE term_id=?", term.id()));
            }

            @Test
            void studentChangesAfterDecision() throws Exception {
                var term = openTerm(List.of(candidate(UUID.randomUUID(), 3, 1, "09:00:00", "10:00:00")));
                var attempt = request(term.sections().getFirst(), UUID.randomUUID());
                var sourceActive = new java.util.concurrent.atomic.AtomicBoolean(true);
                var calls = new java.util.concurrent.atomic.AtomicInteger();
                var manager = new JdbcTransactionManager(dataSource) {
                    @Override
                    protected void doCommit(DefaultTransactionStatus status) {
                        // The decision, writes, and audit are already in this transaction.
                        if (!status.isReadOnly()) sourceActive.set(false);
                        super.doCommit(status);
                    }
                };
                var outcome = command(manager).register(attempt.idempotency(), attempt.section().id(),
                        attempt.correlation(), RegistrationDeadline.start(), () -> {
                            calls.incrementAndGet();
                            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager
                                    .isActualTransactionActive());
                            if (!sourceActive.get()) throw Failure.STUDENT_INACTIVE.reject();
                            return new Evidence(attempt.student(), 1, databaseClock(), System.nanoTime());
                        });
                assertFalse(sourceActive.get());
                assertEquals(1, calls.get());
                assertEquals(201, outcome.response().status());
                assertEffects(attempt, 1);
            }

            @Test
            void claimWaitTimeout409() throws Exception {
                var term = openTerm(List.of(candidate(UUID.randomUUID(), 3, 1, "09:00:00", "10:00:00")));
                var attempt = request(term.sections().getFirst(), UUID.randomUUID());
                var identity = attempt.idempotency().identity();
                try (var blocker = dataSource.getConnection(); var claim = blocker.prepareStatement("""
                        INSERT INTO idempotency_requests(request_id,principal_issuer,principal_subject,http_method,
                            resource_path,idempotency_key,request_hash) VALUES (?,?,?,?,?,?,?)
                        """)) {
                    blocker.setAutoCommit(false);
                    claim.setObject(1, UUID.randomUUID());
                    claim.setString(2, identity.issuer());
                    claim.setString(3, identity.subject());
                    claim.setString(4, identity.method());
                    claim.setString(5, identity.path());
                    claim.setString(6, identity.key());
                    claim.setString(7, attempt.idempotency().hash());
                    assertEquals(1, claim.executeUpdate());
                    var result = assertThrows(Rejected.class, () -> register(attempt));
                    assertEquals(Failure.REQUEST_IN_PROGRESS, result.failure());
                    assertEquals(409, result.failure().status());
                    assertEquals(1, metrics.counter("sdu.enrollment.database.lock.timeouts").count());
                    blocker.rollback();
                }
                assertEffects(attempt, 0);
                assertEquals(201, register(attempt).response().status());
                assertEffects(attempt, 1);
            }
        }

        @Test
        void success() throws Exception {
            var term = openTerm(List.of(candidate(UUID.randomUUID(), 3, 2, "09:00:00", "10:00:00")));
            var request = request(term.sections().getFirst(), UUID.randomUUID());
            var result = register(request);
            assertFalse(result.replay());
            assertEquals(201, result.response().status());
            assertEquals("ACTIVE", result.response().body().required("status").asString());
            assertEquals(3, result.response().body().required("creditsInTerm").asInt());
            assertEffects(request, 1);
            assertEquals(1, count("SELECT used_seats FROM seat_ledger WHERE section_id=?", request.section().id()));
            assertEquals(1, count("SELECT count(*) FROM audit_records WHERE correlation_id=? AND outcome='SUCCESS'",
                    request.correlation()));
            assertEquals(1, metrics.counter("sdu.enrollment.registration.accepted").count());
            assertTrue(register(request).replay());
            assertEquals(1, metrics.counter("sdu.enrollment.registration.accepted").count());
        }

        @Test
        void firstStateRace() throws Exception {
            var term = openTerm(List.of(candidate(UUID.randomUUID(), 3, 5, "08:00:00", "09:00:00"),
                    candidate(UUID.randomUUID(), 4, 5, "09:00:00", "10:00:00")));
            var student = UUID.randomUUID();
            var results = race(term.sections().stream().map(section -> request(section, student)).toList());
            assertEquals(List.of("201", "201"), results);
            assertEquals(1, count("SELECT count(*) FROM student_term_state WHERE term_id=? AND student_id=?", term.id(), student));
            assertEquals(7, count("SELECT credits FROM student_term_state WHERE term_id=? AND student_id=?", term.id(), student));
        }

        @Test
        void lastSeat100() throws Exception {
            var term = openTerm(List.of(candidate(UUID.randomUUID(), 3, 1, "08:00:00", "09:00:00")));
            var section = term.sections().getFirst();
            var requests = java.util.stream.IntStream.range(0, 100)
                    .mapToObj(ignored -> request(section, UUID.randomUUID())).toList();
            List<String> results;
            try (var worker = Executors.newSingleThreadExecutor(); var blocker = dataSource.getConnection()) {
                blocker.setAutoCommit(false);
                try (var lock = blocker.prepareStatement("SELECT used_seats FROM seat_ledger WHERE section_id=? FOR UPDATE")) {
                    lock.setObject(1, section.id());
                    assertTrue(lock.executeQuery().next());
                }
                var competing = worker.submit(() -> race(requests));
                try {
                    long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
                    while (count("""
                            SELECT count(*) FROM pg_stat_activity WHERE usename=current_user AND wait_event_type='Lock'
                                AND query LIKE 'SELECT used_seats FROM seat_ledger WHERE section_id=%FOR UPDATE'
                            """) < 2) {
                        assertTrue(System.nanoTime() < deadline, "Contenders must reach the PostgreSQL seat lock");
                        Thread.sleep(5);
                    }
                } finally {
                    blocker.rollback();
                }
                results = competing.get(12, TimeUnit.SECONDS);
            }
            assertEquals(1, results.stream().filter("201"::equals).count(), results.toString());
            assertEquals(99, results.stream().filter("SECTION_FULL"::equals).count(), results.toString());
            assertEquals(1, count("SELECT used_seats FROM seat_ledger WHERE section_id=?", section.id()));
            assertEquals(1, count("SELECT count(*) FROM registrations WHERE section_id=? AND status='ACTIVE'", section.id()));
            assertEquals(1, count("SELECT count(*) FROM student_term_state WHERE term_id=?", term.id()));
            assertEquals(3, count("SELECT credits FROM student_term_state WHERE term_id=?", term.id()));
        }

        @Test
        void creditRace() throws Exception {
            var term = openTerm(List.of(candidate(UUID.randomUUID(), 6, 6, "07:00:00", "08:00:00"),
                    candidate(UUID.randomUUID(), 6, 6, "08:00:00", "09:00:00"),
                    candidate(UUID.randomUUID(), 6, 6, "09:00:00", "10:00:00"),
                    candidate(UUID.randomUUID(), 3, 6, "10:00:00", "11:00:00"),
                    candidate(UUID.randomUUID(), 3, 6, "11:00:00", "12:00:00"),
                    candidate(UUID.randomUUID(), 3, 6, "12:00:00", "13:00:00")));
            var student = UUID.randomUUID();
            for (var section : term.sections().subList(0, 4)) register(request(section, student));
            var attempts = term.sections().subList(4, 6).stream().map(section -> request(section, student)).toList();
            var results = race(attempts);
            assertEquals(1, results.stream().filter("201"::equals).count(), results.toString());
            assertEquals(1, results.stream().filter("CREDIT_LIMIT_EXCEEDED"::equals).count(), results.toString());
            assertEquals(24, count("SELECT credits FROM student_term_state WHERE term_id=? AND student_id=?", term.id(), student));
            assertEquals(24, count("SELECT sum(credits) FROM registrations WHERE term_id=? AND student_id=? AND status='ACTIVE'",
                    term.id(), student));
            for (int attempt = 0; attempt < attempts.size(); attempt++) {
                assertEffects(attempts.get(attempt), "201".equals(results.get(attempt)) ? 1 : 0);
            }
        }

        @Test
        void duplicateSection() throws Exception {
            var section = openTerm(List.of(candidate(UUID.randomUUID(), 3, 1, "09:00:00", "10:00:00"))).sections().getFirst();
            var student = UUID.randomUUID();
            register(request(section, student));
            reject(request(section, student), Failure.ALREADY_ENROLLED);
        }

        @Test
        void duplicateCourse() throws Exception {
            var course = UUID.randomUUID();
            var term = openTerm(List.of(candidate(course, 3, 1, "09:00:00", "10:00:00"),
                    candidate(course, 3, 1, "09:00:00", "10:00:00")));
            var student = UUID.randomUUID();
            register(request(term.sections().getFirst(), student));
            reject(request(term.sections().getLast(), student), Failure.SUBJECT_DUPLICATE);
        }

        @Test
        void scheduleConflict() throws Exception {
            var term = openTerm(List.of(candidate(UUID.randomUUID(), 3, 1, "09:00:00", "10:00:00"),
                    candidate(UUID.randomUUID(), 3, 1, "09:59:00", "11:00:00")));
            var student = UUID.randomUUID();
            register(request(term.sections().getFirst(), student));
            var request = request(term.sections().getLast(), student);
            reject(request, Failure.SCHEDULE_CONFLICT);
            assertEquals(1, count("SELECT count(*) FROM audit_records WHERE correlation_id=? AND outcome='REJECTED'"
                    + " AND reason='SCHEDULE_CONFLICT'", request.correlation()));
            assertEquals(1, metrics.counter("sdu.enrollment.registration.rejected", "code", "SCHEDULE_CONFLICT").count());
        }

        @Test
        void eligibilityExpires() throws Exception {
            var term = openTerm(List.of(candidate(UUID.randomUUID(), 3, 1, "09:00:00", "10:00:00")));
            var request = request(term.sections().getFirst(), UUID.randomUUID());
            try (var worker = Executors.newSingleThreadExecutor(); var blocker = dataSource.getConnection()) {
                blocker.setAutoCommit(false);
                try (var lock = blocker.prepareStatement("SELECT term_id FROM enrollment_terms WHERE term_id=? FOR UPDATE")) {
                    lock.setObject(1, term.id());
                    assertTrue(lock.executeQuery().next());
                }
                var checked = databaseClock().minusMillis(4550);
                var outcome = worker.submit(() -> assertThrows(Rejected.class, () -> command().register(request.idempotency(),
                        request.section().id(), request.correlation(), RegistrationDeadline.start(),
                        () -> new Evidence(request.student(), 1, checked, System.nanoTime()))).failure());
                try {
                    long observeUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(450);
                    while (count("SELECT count(*) FROM pg_locks WHERE NOT granted") == 0) {
                        assertTrue(System.nanoTime() < observeUntil, "Expected term lock wait");
                        Thread.sleep(5);
                    }
                    while (!databaseClock().isAfter(checked.plusSeconds(5))) Thread.sleep(5);
                } finally {
                    blocker.rollback();
                }
                assertEquals(Failure.ELIGIBILITY_EXPIRED, outcome.get(3, TimeUnit.SECONDS));
            }
            assertEffects(request, 0);
        }

        @Test
        void existingIntegrityBlockRejectsRegistration() throws Exception {
            var term = openTerm(List.of(candidate(UUID.randomUUID(), 3, 1, "09:00:00", "10:00:00")));
            var attempt = request(term.sections().getFirst(), UUID.randomUUID());
            jdbc.update("""
                    INSERT INTO integrity_blocks(block_id,term_id,scope,resource_id,reason,evidence)
                    VALUES (?,?,'SECTION',?,'FIXTURE_INTEGRITY_BLOCK','{}')
                    """, UUID.randomUUID(), term.id(), attempt.section().id());
            reject(attempt, Failure.RESOURCE_INTEGRITY_BLOCKED);
            assertEffects(attempt, 0);
        }

        @Test
        void rollbackAfterRegistrationInsert() throws Exception {
            rollbackFault("seat_ledger", "BEFORE UPDATE", "NEW.section_id", false);
        }

        @Test
        void rollbackAfterSeatUpdate() throws Exception {
            rollbackFault("student_term_state", "BEFORE UPDATE", "NEW.term_id", false);
        }

        @Test
        void outboxFailureRollsBack() throws Exception {
            rollbackFault("outbox_events", "BEFORE INSERT", "NEW.correlation_id", false);
        }

        @Test
        void auditFailureRollsBack() throws Exception {
            rollbackFault("audit_records", "BEFORE INSERT", "NEW.correlation_id", false);
        }

        @Test
        void commitFailureNo201() throws Exception {
            rollbackFault("outbox_events", "AFTER INSERT", "NEW.correlation_id", true);
        }

        private void rollbackFault(String table, String operation, String selector, boolean deferred) throws Exception {
            var term = openTerm(List.of(candidate(UUID.randomUUID(), 3, 1, "09:00:00", "10:00:00")));
            var request = request(term.sections().getFirst(), UUID.randomUUID());
            var value = switch (table) {
                case "seat_ledger" -> request.section().id();
                case "student_term_state" -> term.id();
                default -> request.correlation();
            };
            var owner = new JdbcTemplate(new DriverManagerDataSource(dataSource.getUrl(), "enrollment_migration",
                    Files.readString(secrets.resolve("enrollment_migration"))));
            String name = "registration_fault_" + UUID.randomUUID().toString().replace("-", "");
            String expectedPriorEffect = switch (table) {
                case "seat_ledger" -> "EXISTS (SELECT FROM registrations WHERE section_id=NEW.section_id)";
                case "student_term_state" -> "EXISTS (SELECT FROM seat_ledger WHERE section_id='"
                        + request.section().id() + "'::uuid AND used_seats=1)";
                default -> "true";
            };
            owner.execute("CREATE SEQUENCE " + name + "_observed");
            owner.execute("GRANT USAGE ON SEQUENCE " + name + "_observed TO enrollment_runtime");
            owner.execute("""
                    CREATE FUNCTION %s() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        IF %s = '%s'::uuid THEN
                            IF %s THEN PERFORM nextval('%s_observed'); END IF;
                            RAISE EXCEPTION 'injected registration write failure' USING ERRCODE='23514';
                        END IF;
                        RETURN NEW;
                    END $$;
                    """.formatted(name, selector, value, expectedPriorEffect, name));
            try {
                owner.execute("CREATE " + (deferred ? "CONSTRAINT " : "") + "TRIGGER " + name + " " + operation
                        + " ON " + table + (deferred ? " DEFERRABLE INITIALLY DEFERRED" : "")
                        + " FOR EACH ROW EXECUTE FUNCTION " + name + "()");
                assertThrows(Rejected.class, () -> register(request));
                assertEquals(true, owner.queryForObject("SELECT is_called FROM " + name + "_observed", Boolean.class));
                assertEffects(request, 0);
                assertEquals(0, count("SELECT count(*) FROM student_term_state WHERE term_id=?", term.id()));
                assertEquals(0, count("SELECT count(*) FROM enrollment_pair_state WHERE section_id=?", request.section().id()));
                assertEquals(0, count("SELECT used_seats FROM seat_ledger WHERE section_id=?", request.section().id()));
                assertEquals(0, count("SELECT count(*) FROM audit_records WHERE correlation_id=? AND outcome='SUCCESS'",
                        request.correlation()));
                assertEquals(0, metrics.counter("sdu.enrollment.registration.accepted").count());
            } finally {
                owner.execute("DROP TRIGGER IF EXISTS " + name + " ON " + table);
                owner.execute("DROP FUNCTION " + name + "()");
                owner.execute("DROP SEQUENCE " + name + "_observed");
            }
            assertEquals(201, register(request).response().status());
        }

        private void reject(Attempt request, Failure failure) {
            assertEquals(failure, assertThrows(Rejected.class, () -> register(request)).failure());
            assertEquals(0, count("SELECT count(*) FROM idempotency_requests WHERE idempotency_key=?",
                    request.idempotency().identity().key()));
            assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE correlation_id=?", request.correlation()));
        }

        private void assertEffects(Attempt request, int expected) {
            assertEquals(expected, count("SELECT count(*) FROM registrations WHERE section_id=? AND student_id=?",
                    request.section().id(), request.student()));
            assertEquals(expected, count("SELECT count(*) FROM outbox_events WHERE correlation_id=?", request.correlation()));
            assertEquals(expected, count("SELECT count(*) FROM idempotency_requests WHERE idempotency_key=?",
                    request.idempotency().identity().key()));
        }

        private List<String> race(List<Attempt> attempts) throws Exception {
            var ready = new CountDownLatch(attempts.size());
            var start = new CountDownLatch(1);
            // Bound fixture connection pressure while keeping all requests concurrent at the preflight barrier.
            var admission = new java.util.concurrent.Semaphore(12);
            try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
                var futures = attempts.stream().map(attempt -> workers.submit(() -> {
                    ready.countDown();
                    await(start);
                    admission.acquire();
                    try {
                        return Integer.toString(register(attempt).response().status());
                    } catch (Rejected rejected) {
                        return rejected.failure().name();
                    } finally {
                        admission.release();
                    }
                })).toList();
                try {
                    await(ready);
                } finally {
                    start.countDown();
                }
                var results = new java.util.ArrayList<String>();
                for (var future : futures) results.add(future.get(8, TimeUnit.SECONDS));
                return results;
            }
        }

        private RegistrationIdempotency.Execution register(Attempt request) {
            return register(request, new JdbcTransactionManager(dataSource));
        }

        private RegistrationIdempotency.Execution register(Attempt request, JdbcTransactionManager manager) {
            return command(manager).register(request.idempotency(), request.section().id(), request.correlation(),
                    RegistrationDeadline.start(), () -> new Evidence(request.student(), 1, databaseClock(), System.nanoTime()));
        }

        private RegistrationCommand command() {
            return command(new JdbcTransactionManager(dataSource));
        }

        private RegistrationCommand command(JdbcTransactionManager manager) {
            return new RegistrationCommand(new RegistrationIdempotency(new RegistrationIdempotencyRepository(jdbc), manager, metrics),
                    new RegistrationRepository(jdbc), new RegistrationDecision(new TermOpenRepository(jdbc)),
                    new EnrollmentCreatedOutbox(jdbc), manager, metrics);
        }

        private Instant databaseClock() {
            return new TermOpenRepository(jdbc).clock().toInstant();
        }

        private Attempt request(Candidate section, UUID student) {
            var identity = new RegistrationIdempotency.Identity("https://sdu.example/realms/sdu", student.toString(),
                    "POST", "/api/v1/registrations", UUID.randomUUID().toString());
            return new Attempt(section, student, UUID.randomUUID(), RegistrationIdempotency.Request.create(identity, section.id()));
        }

        private Candidate candidate(UUID course, int credits, int capacity, String start, String end) {
            return new Candidate(UUID.randomUUID(), course, credits, capacity, start, end);
        }

        private OpenTerm openTerm(List<Candidate> candidates) throws Exception {
            return openTerm(candidates, Duration.ofHours(1));
        }

        private OpenTerm openTerm(List<Candidate> candidates, Duration remaining) throws Exception {
            return prepareTerm(candidates, remaining, true);
        }

        private OpenTerm prepareTerm(List<Candidate> candidates, Duration remaining, boolean open) throws Exception {
            var term = UUID.randomUUID();
            var now = new TermOpenRepository(jdbc).clock().withNano(0);
            var events = new java.util.ArrayList<ObjectNode>();
            for (var candidate : candidates) {
                var published = sectionEvent(candidate.id(), term, 2, candidate.capacity());
                var data = (ObjectNode) published.required("data");
                data.put("courseId", candidate.course().toString()).put("credits", candidate.credits());
                var slots = data.putArray("scheduleSlots");
                slots.addObject().put("dayOfWeek", 1).put("startTime", candidate.start()).put("endTime", candidate.end());
                var snapshot = data.deepCopy();
                snapshot.remove(List.of("snapshotHash", "publishedAt"));
                data.put("snapshotHash", InboxEventValidator.canonicalHash(snapshot));
                events.add(published);
                deliverReadiness(published);
            }
            var prepared = preparedEvent(term, events.toArray(ObjectNode[]::new));
            var data = (ObjectNode) prepared.required("data");
            data.put("registrationOpenAt", now.minusHours(1).toInstant().toString())
                    .put("registrationCloseAt", now.plus(remaining).toInstant().toString())
                    .put("paymentDueAt", now.plusDays(1).toInstant().toString());
            var manifest = JSON.createObjectNode();
            for (var key : List.of("termId", "manifestVersion", "registrationOpenAt", "registrationCloseAt",
                    "paymentDueAt")) manifest.set(key, data.required(key));
            manifest.set("expectedSections", JSON.valueToTree(data.required("expectedSections").valueStream()
                    .sorted(java.util.Comparator.comparing(section -> section.required("sectionId").asString())).toList()));
            data.put("manifestHash", InboxEventValidator.canonicalHash(manifest));
            deliverReadiness(prepared);
            assertEquals("READY", termStatus(term), () -> outcome(prepared));
            if (open) {
                new TermOpenService(new TermOpenRepository(jdbc), new TermOpenedOutbox(jdbc),
                        new JdbcTransactionManager(dataSource)).open(term,
                        new TermOpenService.Actor("https://sdu.example/realms/sdu", "catalog-test", UUID.randomUUID()));
            }
            return new OpenTerm(term, candidates);
        }

        private record Candidate(UUID id, UUID course, int credits, int capacity, String start, String end) {}

        private record OpenTerm(UUID id, List<Candidate> sections) {}

        private record Attempt(Candidate section, UUID student, UUID correlation, RegistrationIdempotency.Request idempotency) {}
    }

    @Nested
    class CancellationIT {
        private final RegistrationIT creation = new RegistrationIT();
        private final UUID student = UUID.randomUUID();
        private final UUID trace = UUID.randomUUID();
        private final RegistrationCancellation.Actor actor = new RegistrationCancellation.Actor(
                "https://sdu.example/realms/sdu", student.toString(), trace);

        @Test
        void successCore() throws Exception {
            var term = openTerm();
            var id = create(term);
            cancel(id);
            assertCancelled(term, id);
            var body = JSON.readTree(jdbc.queryForObject("""
                    SELECT payload::text FROM outbox_events WHERE aggregate_id=? AND event_type='EnrollmentCancelled.v1'
                    """, String.class, id));
            assertEquals("EnrollmentCancelled.v1", body.required("eventType").asString());
            assertEquals("Registration", body.required("aggregateType").asString());
            assertEquals("enrollment-service", body.required("producer").asString());
            assertEquals(id.toString(), body.required("aggregateId").asString());
            assertEquals(2, body.required("aggregateVersion").asInt());
            assertEquals(trace.toString(), body.required("correlationId").asString());
            assertTrue(body.required("causationId").isNull());
            var data = body.required("data");
            assertEquals(id.toString(), data.required("registrationId").asString());
            assertEquals(student.toString(), data.required("studentId").asString());
            assertEquals(term.id().toString(), data.required("termId").asString());
            assertEquals(term.sections().getFirst().id().toString(), data.required("sectionId").asString());
            assertEquals(term.sections().getFirst().course().toString(), data.required("courseId").asString());
            assertEquals("DBI101", data.required("courseCode").asString());
            assertEquals(3, data.required("credits").asInt());
            assertEquals("CANCELLED", data.required("status").asString());
            assertEquals(2, data.required("enrollmentPairVersion").asInt());
            assertEquals(jdbc.queryForObject("SELECT registered_at FROM registrations WHERE registration_id=?",
                    OffsetDateTime.class, id).toInstant(), Instant.parse(data.required("registeredAt").asString()));
            assertEquals(jdbc.queryForObject("SELECT cancelled_at FROM registrations WHERE registration_id=?",
                    OffsetDateTime.class, id).toInstant(), Instant.parse(data.required("cancelledAt").asString()));
            assertEquals(body.required("occurredAt"), data.required("cancelledAt"));
            assertEquals(1, count("""
                    SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='EnrollmentCancelled.v1'
                        AND routing_key='university.enrollment.cancelled.v1' AND payload_hash=?
                    """, id, InboxEventValidator.canonicalHash(body)));
            assertEquals(1, count("""
                    SELECT count(*) FROM audit_records WHERE resource_id=? AND correlation_id=?
                        AND actor_issuer=? AND actor_subject=? AND action='REGISTRATION_CANCEL' AND outcome='SUCCESS'
                    """, id, trace, actor.issuer(), actor.subject()));
        }

        @Test
        void doubleDelete() throws Exception {
            var term = openTerm();
            var id = create(term);
            var secondTrace = UUID.randomUUID();
            try (var executor = Executors.newVirtualThreadPerTaskExecutor();
                 var blocker = dataSource.getConnection()) {
                blocker.setAutoCommit(false);
                try (var lock = blocker.prepareStatement("""
                        SELECT credits FROM student_term_state WHERE student_id=? AND term_id=? FOR UPDATE
                        """)) {
                    lock.setObject(1, student);
                    lock.setObject(2, term.id());
                    assertTrue(lock.executeQuery().next());
                }
                var first = executor.submit(() -> cancel(id));
                var second = executor.submit(() -> command().cancel(id, new RegistrationCancellation.Actor(
                        actor.issuer(), actor.subject(), secondTrace), () -> student));
                awaitWaiters(2);
                try (var probe = dataSource.getConnection(); var lock = probe.prepareStatement(
                        "SELECT registration_id FROM registrations WHERE registration_id=? FOR UPDATE NOWAIT")) {
                    lock.setObject(1, id);
                    assertTrue(lock.executeQuery().next(), "Cancellation must wait for student state before registration");
                }
                blocker.rollback();
                first.get(5, TimeUnit.SECONDS);
                second.get(5, TimeUnit.SECONDS);
            }
            assertCancelled(term, id);
            assertEquals(1, count("""
                    SELECT count(*) FROM audit_records WHERE resource_id=? AND action='REGISTRATION_CANCEL' AND outcome='SUCCESS'
                    """, id));
        }

        @Test
        void createCancelRace() throws Exception {
            var term = openTerm();
            var id = create(term);
            var start = new CountDownLatch(1);
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var cancellation = executor.submit(() -> { await(start); return cancel(id); });
                var registration = executor.submit(() -> {
                    await(start);
                    try {
                        return create(term);
                    } catch (Rejected rejected) {
                        assertEquals(Failure.ALREADY_ENROLLED, rejected.failure());
                        return null;
                    }
                });
                start.countDown();
                cancellation.get(5, TimeUnit.SECONDS);
                var replacement = registration.get(5, TimeUnit.SECONDS);
                assertEquals(replacement == null ? 0 : 1,
                        count("SELECT count(*) FROM registrations WHERE term_id=? AND status='ACTIVE'", term.id()));
                assertCounters(term, replacement == null ? 0 : 1);
                assertEquals("CANCELLED", state(id));
                assertEquals(1, cancelEvents(id));
            }
        }

        @Test
        void wrongOwner404() throws Exception {
            var term = openTerm();
            var id = create(term);
            try (var blocker = dataSource.getConnection(); var lock = blocker.prepareStatement(
                    "SELECT term_id FROM enrollment_terms WHERE term_id=? FOR UPDATE")) {
                blocker.setAutoCommit(false);
                lock.setObject(1, term.id());
                assertTrue(lock.executeQuery().next());
                assertEquals(Failure.RESOURCE_NOT_FOUND,
                        assertThrows(Rejected.class, () -> command().cancel(id, actor, UUID::randomUUID)).failure());
                blocker.rollback();
            }
            assertEquals("ACTIVE", state(id));
            assertCounters(term, 1);
            assertEquals(0, cancelEvents(id));
            assertEquals(1, count("""
                    SELECT count(*) FROM audit_records WHERE resource_id=? AND correlation_id=?
                        AND action='REGISTRATION_CANCEL' AND outcome='REJECTED' AND reason='RESOURCE_NOT_FOUND'
                    """, id, trace));
        }

        @Test
        void reenrollNewIdAndVersion() throws Exception {
            var term = openTerm();
            var original = creation.request(term.sections().getFirst(), student);
            var accepted = creation.register(original);
            var id = accepted.response().resourceId();
            cancel(id);
            String previous = jdbc.queryForObject("SELECT to_jsonb(r)::text FROM registrations r WHERE registration_id=?",
                    String.class, id);
            var replay = creation.register(original);
            assertTrue(replay.replay());
            assertEquals(id, replay.response().resourceId());
            assertEquals(accepted.response().status(), replay.response().status());
            assertEquals(accepted.response().headers(), replay.response().headers());
            assertEquals(InboxEventValidator.canonicalHash(accepted.response().body()),
                    InboxEventValidator.canonicalHash(replay.response().body()));
            var replacement = create(term);
            assertNotEquals(id, replacement);
            cancel(id);
            assertEquals(previous, jdbc.queryForObject("SELECT to_jsonb(r)::text FROM registrations r WHERE registration_id=?",
                    String.class, id));
            assertEquals(1, count("""
                    SELECT count(*) FROM registrations WHERE registration_id=? AND status='ACTIVE'
                        AND version=1 AND enrollment_pair_version=3
                    """, replacement));
            assertEquals(1, count("""
                    SELECT count(*) FROM enrollment_pair_state WHERE section_id=? AND latest_registration_id=?
                        AND pair_version=3 AND desired_status='ENROLLED'
                    """, term.sections().getFirst().id(), replacement));
            assertCounters(term, 1);
            assertEquals(1, cancelEvents(id));
        }

        @Test
        void cancelledRetryAfterClose() throws Exception {
            var term = creation.openTerm(List.of(candidate()), Duration.ofSeconds(4));
            var id = create(term);
            cancel(id);
            var end = jdbc.queryForObject("SELECT registration_close_at FROM enrollment_terms WHERE term_id=?",
                    OffsetDateTime.class, term.id());
            while (new TermOpenRepository(jdbc).clock().isBefore(end)) Thread.sleep(20);
            assertEquals(1, jdbc.update("""
                    UPDATE enrollment_terms SET lifecycle_status='CLOSED', lifecycle_version=lifecycle_version+1,
                        closed_at=clock_timestamp(), closure_id=?, final_registration_count=0, final_snapshot_hash=?
                    WHERE term_id=? AND registration_close_at<=clock_timestamp()
                    """, UUID.randomUUID(), "4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945", term.id()));
            cancel(id);
            assertCancelled(term, id);
            assertEquals(1, count("""
                    SELECT count(*) FROM audit_records WHERE resource_id=? AND action='REGISTRATION_CANCEL' AND outcome='SUCCESS'
                    """, id));
        }

        @Test
        void auditFailureRollsBack() throws Exception {
            var term = openTerm();
            var id = create(term);
            var owner = new JdbcTemplate(new DriverManagerDataSource(dataSource.getUrl(), "enrollment_migration",
                    Files.readString(secrets.resolve("enrollment_migration"))));
            owner.execute("CREATE SEQUENCE cancel_audit_observed");
            owner.execute("GRANT USAGE ON SEQUENCE cancel_audit_observed TO enrollment_runtime");
            owner.execute("""
                    CREATE FUNCTION fail_cancel_audit() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        IF NEW.correlation_id='%s'::uuid AND NEW.outcome='SUCCESS' THEN
                            IF EXISTS (SELECT FROM registrations WHERE registration_id=NEW.resource_id AND status='CANCELLED')
                               AND EXISTS (SELECT FROM outbox_events WHERE aggregate_id=NEW.resource_id AND event_type='EnrollmentCancelled.v1')
                               AND EXISTS (SELECT FROM seat_ledger WHERE section_id='%s' AND used_seats=0)
                               AND EXISTS (SELECT FROM student_term_state WHERE term_id='%s' AND student_id='%s' AND credits=0)
                               AND EXISTS (SELECT FROM enrollment_pair_state WHERE latest_registration_id=NEW.resource_id
                                   AND pair_version=2 AND desired_status='UNENROLLED') THEN
                                PERFORM nextval('cancel_audit_observed');
                            END IF;
                            RAISE EXCEPTION 'injected cancellation audit failure' USING ERRCODE='23514';
                        END IF;
                        RETURN NEW;
                    END $$;
                    CREATE TRIGGER fail_cancel_audit BEFORE INSERT ON audit_records
                        FOR EACH ROW EXECUTE FUNCTION fail_cancel_audit();
                    """.formatted(trace, term.sections().getFirst().id(), term.id(), student));
            try {
                assertEquals(Failure.DEPENDENCY_UNAVAILABLE, assertThrows(Rejected.class, () -> cancel(id)).failure());
                assertEquals(true, owner.queryForObject("SELECT is_called FROM cancel_audit_observed", Boolean.class));
                assertEquals("ACTIVE", state(id));
                assertCounters(term, 1);
                assertEquals(0, cancelEvents(id));
                assertEquals(0, count("SELECT count(*) FROM audit_records WHERE correlation_id=? AND outcome='SUCCESS'", trace));
                assertEquals(1, count("""
                        SELECT count(*) FROM enrollment_pair_state WHERE latest_registration_id=?
                            AND pair_version=1 AND desired_status='ENROLLED'
                        """, id));
            } finally {
                owner.execute("DROP TRIGGER fail_cancel_audit ON audit_records; DROP FUNCTION fail_cancel_audit(); DROP SEQUENCE cancel_audit_observed");
            }
            cancel(id);
            assertCancelled(term, id);
        }

        private RegistrationCancellation command() {
            return new RegistrationCancellation(new RegistrationRepository(jdbc), new TermOpenRepository(jdbc),
                    new EnrollmentCreatedOutbox(jdbc), new JdbcTransactionManager(dataSource));
        }

        private Void cancel(UUID id) {
            command().cancel(id, actor, () -> student);
            return null;
        }

        private RegistrationIT.OpenTerm openTerm() throws Exception {
            return creation.openTerm(List.of(candidate()));
        }

        private RegistrationIT.Candidate candidate() {
            return creation.candidate(UUID.randomUUID(), 3, 1, "09:00:00", "10:00:00");
        }

        private UUID create(RegistrationIT.OpenTerm term) {
            return creation.register(creation.request(term.sections().getFirst(), student)).response().resourceId();
        }

        private void assertCancelled(RegistrationIT.OpenTerm term, UUID id) {
            assertCounters(term, 0);
            assertEquals(1, count("""
                    SELECT count(*) FROM registrations WHERE registration_id=? AND status='CANCELLED'
                        AND version=2 AND enrollment_pair_version=2 AND cancelled_at IS NOT NULL
                    """, id));
            assertEquals(1, count("""
                    SELECT count(*) FROM enrollment_pair_state WHERE latest_registration_id=?
                        AND pair_version=2 AND desired_status='UNENROLLED'
                    """, id));
            assertEquals(1, cancelEvents(id));
        }

        private void assertCounters(RegistrationIT.OpenTerm term, int active) {
            assertEquals(active, count("SELECT used_seats FROM seat_ledger WHERE section_id=?", term.sections().getFirst().id()));
            assertEquals(active * 3, count("SELECT credits FROM student_term_state WHERE term_id=? AND student_id=?", term.id(), student));
        }

        private String state(UUID id) {
            return jdbc.queryForObject("SELECT status FROM registrations WHERE registration_id=?", String.class, id);
        }

        private int cancelEvents(UUID id) {
            return count("SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='EnrollmentCancelled.v1'", id);
        }

        private void awaitWaiters(int expected) throws Exception {
            long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
            while (count("""
                    SELECT count(*) FROM pg_stat_activity WHERE usename=current_user AND wait_event_type='Lock'
                        AND query LIKE '%FROM student_term_state WHERE student_id=%FOR UPDATE%'
                    """) < expected) {
                assertTrue(System.nanoTime() < deadline, "Cancellation did not wait for student state");
                Thread.sleep(5);
            }
        }
    }

    @Nested
    class IntegrityIT {
        private static final String ISSUER = "urn:sdu:enrollment:test";
        private static final String SUBJECT = "counter-integrity-test-scheduler";
        private static final String METRIC = "sdu.enrollment.integrity.discrepancies";
        private final RegistrationIT creation = new RegistrationIT();
        private final TermCloseIT closing = new TermCloseIT();
        private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        private final CounterIntegrityChecker checker = new CounterIntegrityChecker(new EnrollmentIntegrityRepository(jdbc),
                new TermOpenRepository(jdbc), new JdbcTransactionManager(dataSource), metrics, ISSUER, SUBJECT);

        @Test
        void detectSeatMismatch() throws Exception {
            var section = closing.candidate();
            var term = creation.openTerm(List.of(section));
            creation.register(creation.request(section, UUID.randomUUID()));
            assertEquals(0, checker.check(term.id()));
            setSeats(section.id(), 2);
            assertEquals(1, checker.check(term.id()));
            assertBlock(term.id(), "SECTION", section.id(), "SEAT_COUNTER_MISMATCH", 1, 2);
            assertEquals(1, metrics.counter(METRIC).count());
        }

        @Test
        void detectCreditMismatch() throws Exception {
            var section = closing.candidate();
            var term = creation.openTerm(List.of(section));
            var student = UUID.randomUUID();
            creation.register(creation.request(section, student));
            setCredits(term.id(), student, 4);
            assertEquals(1, checker.check(term.id()));
            assertBlock(term.id(), "STUDENT_TERM", student, "CREDIT_COUNTER_MISMATCH", 3, 4);
            assertEquals(1, metrics.counter(METRIC).count());
        }

        @Test
        void blockedMutation503() throws Exception {
            var first = closing.candidate();
            var second = creation.candidate(UUID.randomUUID(), 3, 4, "10:00:00", "11:00:00");
            var term = creation.openTerm(List.of(first, second));
            var student = UUID.randomUUID();
            var original = creation.request(first, student);
            var registration = creation.register(original).response().resourceId();
            setSeats(first.id(), 2);
            setCredits(term.id(), student, 4);
            assertEquals(2, checker.check(term.id()));
            var seatRejection = creation.request(first, UUID.randomUUID());
            assertBlocked(() -> creation.register(seatRejection));
            assertBlocked(() -> creation.register(creation.request(second, student)));
            assertBlocked(() -> closing.cancel(registration, student, new JdbcTransactionManager(dataSource)));
            assertEquals(0, count("SELECT count(*) FROM idempotency_requests WHERE idempotency_key=?",
                    seatRejection.idempotency().identity().key()));
            assertEquals(201, creation.register(creation.request(second, UUID.randomUUID())).response().status());
            assertEquals(registration, creation.register(original).response().resourceId());
            assertEquals(2, count("SELECT count(*) FROM registrations WHERE term_id=? AND status='ACTIVE'", term.id()));
        }

        @Test
        void closeBlocked() throws Exception {
            var term = closing.dueReady();
            setSeats(term.sections().getFirst().id(), 1);
            assertEquals(1, checker.check(term.id()));
            var error = assertThrows(TermOpenService.Rejected.class, () -> closing.close(term.id()));
            assertEquals(503, error.status());
            assertEquals("RESOURCE_INTEGRITY_BLOCKED", error.code());
            assertEquals("READY", termStatus(term.id()));
            assertEquals(0, closing.closeEvents(term.id()));
            assertFalse(new TermOpenRepository(jdbc).dueForClosing().contains(term.id()));
            assertEquals(1, count("""
                    SELECT count(*) FROM audit_records WHERE resource_id=? AND action='TERM_CLOSE'
                        AND outcome='REJECTED' AND reason='RESOURCE_INTEGRITY_BLOCKED'
                    """, term.id()));
        }

        @Test
        void noAutoRepair() throws Exception {
            var section = closing.candidate();
            var term = creation.openTerm(List.of(section));
            var student = UUID.randomUUID();
            creation.register(creation.request(section, student));
            setSeats(section.id(), 2);
            setCredits(term.id(), student, 4);
            assertEquals(2, checker.check(term.id()));
            var original = jdbc.queryForList("SELECT * FROM integrity_blocks WHERE term_id=? ORDER BY scope", term.id());
            assertEquals(0, checker.check(term.id()));
            assertEquals(2, count("SELECT used_seats FROM seat_ledger WHERE section_id=?", section.id()));
            assertEquals(4, count("SELECT credits FROM student_term_state WHERE term_id=? AND student_id=?",
                    term.id(), student));
            assertEquals(original, jdbc.queryForList("SELECT * FROM integrity_blocks WHERE term_id=? ORDER BY scope", term.id()));
            assertEquals(2, metrics.counter(METRIC).count());
            assertEquals(2, count("SELECT count(*) FROM audit_records WHERE action='INTEGRITY_BLOCK' AND resource_id IN (?,?)",
                    section.id(), student));
        }

        @Test
        void exclusiveBarrierWaitsForAdmittedWriter() throws Exception {
            var section = closing.candidate();
            var term = creation.openTerm(List.of(section));
            var gate = closing.new CommitGate();
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var writer = executor.submit(() -> creation.register(creation.request(section, UUID.randomUUID()), gate));
                try {
                    assertTrue(gate.admitted.await(5, TimeUnit.SECONDS));
                    var reconciliation = executor.submit(() -> checker.check(term.id()));
                    closing.awaitTermWait("FOR UPDATE");
                    assertFalse(reconciliation.isDone());
                    gate.finish.countDown();
                    assertEquals(201, writer.get(5, TimeUnit.SECONDS).response().status());
                    assertEquals(0, reconciliation.get(5, TimeUnit.SECONDS));
                    assertEquals(0, metrics.counter(METRIC).count());
                } finally {
                    gate.finish.countDown();
                }
            }
        }

        @Test
        void auditFailureRollsBackBlockAndMetric() throws Exception {
            var term = closing.dueReady();
            var section = term.sections().getFirst();
            setSeats(section.id(), 1);
            var owner = maintenance();
            owner.execute("""
                    ALTER TABLE audit_records ADD CONSTRAINT integrity_audit_failure
                    CHECK (action <> 'INTEGRITY_BLOCK') NOT VALID
                    """);
            try {
                assertThrows(org.springframework.dao.DataAccessException.class, () -> checker.check(term.id()));
                assertEquals(0, count("SELECT count(*) FROM integrity_blocks WHERE term_id=?", term.id()));
                assertEquals(0, metrics.counter(METRIC).count());
                assertEquals(1, count("SELECT used_seats FROM seat_ledger WHERE section_id=?", section.id()));
            } finally {
                owner.execute("ALTER TABLE audit_records DROP CONSTRAINT integrity_audit_failure");
            }
            assertEquals(1, checker.check(term.id()));
            assertBlock(term.id(), "SECTION", section.id(), "SEAT_COUNTER_MISMATCH", 0, 1);
        }

        @Test
        void scheduledCheckPersistsBlock() throws Exception {
            var term = closing.dueReady();
            var section = term.sections().getFirst();
            setSeats(section.id(), 1);
            try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
                context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                        "integrity-fixture", Map.of("SDU_ENROLLMENT_INTEGRITY_INTERVAL_MS", "50",
                        "SDU_ENROLLMENT_SCHEDULER_ISSUER", ISSUER, "SDU_ENROLLMENT_INTEGRITY_SCHEDULER_SUBJECT", SUBJECT)));
                context.registerBean(org.springframework.jdbc.core.JdbcOperations.class, () -> jdbc);
                context.registerBean(org.springframework.transaction.PlatformTransactionManager.class,
                        () -> new JdbcTransactionManager(dataSource));
                context.registerBean(io.micrometer.core.instrument.MeterRegistry.class, () -> metrics);
                context.register(CounterIntegrityChecker.class, TermOpenRepository.class, EnrollmentIntegrityRepository.class);
                context.refresh();
                long limit = System.nanoTime() + Duration.ofSeconds(8).toNanos();
                while (count("SELECT count(*) FROM integrity_blocks WHERE term_id=?", term.id()) == 0
                        || metrics.counter(METRIC).count() == 0) {
                    assertTrue(System.nanoTime() < limit, "Scheduled integrity scan did not persist and report the incident");
                    Thread.sleep(20);
                }
                assertBlock(term.id(), "SECTION", section.id(), "SEAT_COUNTER_MISMATCH", 0, 1);
            }
        }

        private JdbcTemplate maintenance() throws Exception {
            return new JdbcTemplate(new DriverManagerDataSource(dataSource.getUrl(), "enrollment_migration",
                    Files.readString(secrets.resolve("enrollment_migration"))));
        }

        private void setSeats(UUID section, int used) throws Exception {
            assertEquals(1, maintenance().update("UPDATE seat_ledger SET used_seats=? WHERE section_id=?", used, section));
        }

        private void setCredits(UUID term, UUID student, int credits) throws Exception {
            assertEquals(1, maintenance().update("UPDATE student_term_state SET credits=? WHERE term_id=? AND student_id=?",
                    credits, term, student));
        }

        private void assertBlock(UUID term, String scope, UUID resource, String reason, long expected, long observed) {
            var row = jdbc.queryForMap("""
                    SELECT reason,evidence::text AS evidence FROM integrity_blocks
                    WHERE term_id=? AND scope=? AND resource_id=? AND resolved_at IS NULL
                    """, term, scope, resource);
            assertEquals(reason, row.get("reason"));
            var evidence = JSON.readTree((String) row.get("evidence"));
            assertEquals(expected, evidence.required("expected").asLong());
            assertEquals(observed, evidence.required("observed").asLong());
            assertEquals(1, count("""
                    SELECT count(*) FROM audit_records WHERE resource_id=? AND action='INTEGRITY_BLOCK'
                        AND actor_issuer=? AND actor_subject=? AND outcome='SUCCESS' AND reason=?
                        AND correlation_id IS NOT NULL
                    """, resource, ISSUER, SUBJECT, reason));
        }

        private void assertBlocked(org.junit.jupiter.api.function.Executable operation) {
            var error = assertThrows(Rejected.class, operation);
            assertEquals(Failure.RESOURCE_INTEGRITY_BLOCKED, error.failure());
            assertEquals(503, error.failure().status());
        }
    }

    @Nested
    class EnrollmentReadIT {
        private final RegistrationIT creation = new RegistrationIT();
        private final TermCloseIT closing = new TermCloseIT();
        private final EnrollmentReads reads = new EnrollmentReads(new EnrollmentReadRepository(jdbc),
                new TermOpenRepository(jdbc));

        @Test
        void availabilityNotReservation() throws Exception {
            var candidate = creation.candidate(UUID.randomUUID(), 3, 1, "09:00:00", "10:00:00");
            assertEquals("RESOURCE_NOT_FOUND", assertThrows(TermOpenService.Rejected.class,
                    () -> reads.availability(candidate.id())).code());
            var pending = UUID.randomUUID();
            deliverReadiness(sectionEvent(pending, UUID.randomUUID(), 2, 1));
            assertEquals("SECTION_NOT_READY", assertThrows(TermOpenService.Rejected.class,
                    () -> reads.availability(pending)).code());
            var term = creation.openTerm(List.of(candidate));
            var view = reads.availability(candidate.id());
            assertEquals(1, view.availableSeats());
            assertEquals(0, view.usedSeats());
            assertEquals("OPEN", view.registrationStatus());
            assertEquals(0, count("SELECT count(*) FROM registrations WHERE term_id=?", term.id()));
            creation.register(creation.request(candidate, UUID.randomUUID()));
            assertEquals(0, reads.availability(candidate.id()).availableSeats());
            assertEquals(Failure.SECTION_FULL, assertThrows(Rejected.class,
                    () -> creation.register(creation.request(candidate, UUID.randomUUID()))).failure());
        }

        @Test
        void ownListOnly() throws Exception {
            var a = closing.candidate();
            var b = creation.candidate(UUID.randomUUID(), 3, 4, "10:00:00", "11:00:00");
            var term = creation.openTerm(List.of(a, b));
            var owner = UUID.randomUUID();
            var first = creation.register(creation.request(a, owner)).response().resourceId();
            var second = creation.register(creation.request(b, owner)).response().resourceId();
            var foreignOwner = UUID.randomUUID();
            var foreign = creation.register(creation.request(a, foreignOwner)).response().resourceId();
            var expected = List.of(first, second).stream().sorted(java.util.Comparator.comparing(UUID::toString)).toList();
            for (int page = 0; page < 2; page++) {
                var result = reads.list(owner, term.id(), "ACTIVE", page, 1);
                assertEquals(2, result.totalElements());
                assertEquals(2, result.totalPages());
                assertEquals(expected.get(page), result.items().getFirst().registrationId());
            }
            assertEquals(foreignOwner, reads.ownership(foreign).studentId());
            assertEquals("RESOURCE_NOT_FOUND", assertThrows(TermOpenService.Rejected.class,
                    () -> reads.ownership(UUID.randomUUID())).code());
            closing.cancel(first, owner, new JdbcTransactionManager(dataSource));
            assertEquals(first, reads.list(owner, term.id(), "CANCELLED", 0, 100).items().getFirst().registrationId());
            assertEquals(0, reads.list(owner, UUID.randomUUID(), null, 0, 20).totalElements());
            assertTrue(reads.list(owner, term.id(), null, 9_007_199_254_740_991L, 100).items().isEmpty());
        }

        @Test
        void snapshotRequiresClosed() throws Exception {
            var term = closing.dueReady();
            assertNull(reads.lifecycle(term.id()).closureId());
            var error = assertThrows(TermOpenService.Rejected.class,
                    () -> reads.snapshot(term.id(), UUID.randomUUID(), null, 100));
            assertEquals(409, error.status());
            assertEquals("TERM_NOT_CLOSED", error.code());
            closing.close(term.id());
            assertEquals("SNAPSHOT_CONFLICT", assertThrows(TermOpenService.Rejected.class,
                    () -> reads.snapshot(term.id(), UUID.randomUUID(), null, 100)).code());
            assertEquals(404, assertThrows(TermOpenService.Rejected.class,
                    () -> reads.snapshot(UUID.randomUUID(), UUID.randomUUID(), null, 100)).status());
        }

        @Test
        void cursorOtherClosureRejected() throws Exception {
            var first = closeWithRegistrations();
            var second = closing.close(closing.dueReady().id());
            String cursor = reads.snapshot(first.term().id(), first.closureId(), null, 1).nextCursor();
            assertNotNull(cursor);
            for (String rejected : List.of(cursor, "!", "")) {
                var error = assertThrows(TermOpenService.Rejected.class,
                        () -> reads.snapshot(second.term().id(), second.closureId(), rejected, 1));
                assertEquals(400, error.status());
                assertEquals("INVALID_CURSOR", error.code());
            }
        }

        @Test
        void snapshotStableAcrossPages() throws Exception {
            var closed = closeWithRegistrations();
            UUID term = closed.term().id();
            UUID closure = closed.closureId();
            var first = reads.snapshot(term, closure, null, 1);
            var decoded = new String(java.util.Base64.getUrlDecoder().decode(first.nextCursor()), UTF_8);
            assertEquals("{\"closureId\":\"" + closure + "\",\"lastRegistrationId\":\""
                    + first.items().getFirst().registrationId() + "\"}", decoded);
            var second = reads.snapshot(term, closure, first.nextCursor(), 1);
            assertEquals(2, first.totalRegistrations());
            assertEquals(first.totalRegistrations(), second.totalRegistrations());
            assertNull(second.nextCursor());
            assertTrue(first.items().getFirst().registrationId().toString()
                    .compareTo(second.items().getFirst().registrationId().toString()) < 0);
            var full = reads.snapshot(term, closure, null, 100);
            assertEquals(List.of(first.items().getFirst(), second.items().getFirst()), full.items());
            assertEquals(full, reads.snapshot(term, closing.close(term).closureId(), null, 100));
            var state = reads.lifecycle(term);
            assertEquals(2, state.registrationCount());
            assertEquals(InboxEventValidator.canonicalHash(JSON.valueToTree(full.items())), state.snapshotHash());
            var tooLarge = assertThrows(TermOpenService.Rejected.class, () -> reads.snapshot(term, closure, null, 101));
            assertEquals(400, tooLarge.status());
        }

        @Test
        void emptyDigestMatches() throws Exception {
            var closed = closing.close(closing.dueReady().id());
            var view = reads.snapshot(closed.term().id(), closed.closureId(), null, 100);
            assertEquals(0, view.totalRegistrations());
            assertTrue(view.items().isEmpty());
            assertNull(view.nextCursor());
            assertEquals(TermCloseIT.EMPTY_HASH, reads.lifecycle(closed.term().id()).snapshotHash());
        }

        private TermCloseService.Closed closeWithRegistrations() throws Exception {
            var term = creation.openTerm(List.of(closing.candidate()), Duration.ofSeconds(4));
            var section = term.sections().getFirst();
            for (int index = 0; index < 2; index++) {
                creation.register(creation.request(section, UUID.randomUUID()));
            }
            UUID cancelledOwner = UUID.randomUUID();
            UUID cancelled = creation.register(creation.request(section, cancelledOwner)).response().resourceId();
            closing.cancel(cancelled, cancelledOwner, new JdbcTransactionManager(dataSource));
            closing.awaitDatabaseTime(closing.deadline(term.id()));
            return closing.close(term.id());
        }
    }

    @Nested
    class TermCloseIT {
        private static final String EMPTY_HASH = "4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945";
        private final RegistrationIT creation = new RegistrationIT();
        private final TermOpenRepository terms = new TermOpenRepository(jdbc);
        private final TermOpenService.Actor actor =
                new TermOpenService.Actor("https://sdu.example/realms/sdu", "catalog-test", UUID.randomUUID());

        @Test
        void beforeDeadline409() throws Exception {
            var term = creation.openTerm(List.of(candidate()));
            assertEquals("CLOSING_NOT_ALLOWED_YET",
                    assertThrows(TermOpenService.Rejected.class, () -> close(term.id())).code());
            assertEquals("OPEN", termStatus(term.id()));
            assertEquals(0, closeEvents(term.id()));
            assertEquals(1, count("""
                    SELECT count(*) FROM audit_records WHERE resource_id=? AND correlation_id=? AND action='TERM_CLOSE'
                        AND outcome='REJECTED' AND reason='CLOSING_NOT_ALLOWED_YET'
                    """, term.id(), actor.correlation()));
        }

        @Test
        void exactCloseBoundary() throws Exception {
            var term = creation.openTerm(List.of(candidate()), Duration.ofSeconds(3));
            Instant cutoff = deadline(term.id());
            awaitDatabaseTime(cutoff);
            var error = assertThrows(Rejected.class,
                    () -> creation.register(creation.request(term.sections().getFirst(), UUID.randomUUID())));
            assertEquals(Failure.REGISTRATION_CLOSED, error.failure());
            var closed = close(term.id());
            assertFalse(closed.closedAt().toInstant().isBefore(cutoff));
            assertEquals(0, closed.registrationCount());
        }

        @Test
        void waitedRequestRejected() throws Exception {
            var term = creation.openTerm(List.of(candidate()), Duration.ofSeconds(3));
            var request = creation.request(term.sections().getFirst(), UUID.randomUUID());
            Instant cutoff = deadline(term.id());
            try (var executor = Executors.newVirtualThreadPerTaskExecutor(); var blocker = dataSource.getConnection()) {
                blocker.setAutoCommit(false);
                try (var sql = blocker.prepareStatement("SELECT term_id FROM enrollment_terms WHERE term_id=? FOR UPDATE")) {
                    sql.setObject(1, term.id());
                    assertTrue(sql.executeQuery().next());
                }
                awaitDatabaseTime(cutoff.minusMillis(450));
                assertTrue(terms.clock().toInstant().isBefore(cutoff));
                var registration = executor.submit(() -> assertThrows(Rejected.class, () -> creation.register(request)));
                awaitTermWait("FOR SHARE");
                awaitDatabaseTime(cutoff);
                blocker.rollback();
                assertEquals(Failure.REGISTRATION_CLOSED, registration.get(5, TimeUnit.SECONDS).failure());
            }
            assertEquals(0, count("SELECT count(*) FROM registrations WHERE term_id=?", term.id()));
            assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE correlation_id=?", request.correlation()));
            assertEquals(0, count("SELECT count(*) FROM idempotency_requests WHERE idempotency_key=?",
                    request.idempotency().identity().key()));
            assertEquals(0, close(term.id()).registrationCount());
        }

        @Test
        void admittedCommitIncluded() throws Exception {
            var term = creation.openTerm(List.of(candidate()), Duration.ofSeconds(4));
            var section = term.sections().getFirst();
            creation.register(creation.request(section, UUID.randomUUID()));
            var request = creation.request(section, UUID.randomUUID());
            var commitGate = new CommitGate();
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var accepted = executor.submit(() -> creation.register(request, commitGate));
                try {
                    await(commitGate.admitted);
                    assertEquals(1, count("SELECT count(*) FROM registrations WHERE term_id=?", term.id()));
                    awaitDatabaseTime(deadline(term.id()));
                    var closing = executor.submit(() -> close(term.id()));
                    awaitTermWait("FOR UPDATE");
                    assertEquals("OPEN", termStatus(term.id()));
                    assertFalse(closing.isDone());
                    commitGate.finish.countDown();
                    assertEquals(201, accepted.get(5, TimeUnit.SECONDS).response().status());
                    assertSnapshot(term.id(), closing.get(5, TimeUnit.SECONDS), 2);
                } finally {
                    commitGate.finish.countDown();
                }
            }
        }

        @Test
        void cancelCommitIncluded() throws Exception {
            var term = creation.openTerm(List.of(candidate()), Duration.ofSeconds(4));
            UUID student = UUID.randomUUID();
            UUID cancelled = creation.register(creation.request(term.sections().getFirst(), student)).response().resourceId();
            UUID survivor = creation.register(creation.request(term.sections().getFirst(), UUID.randomUUID())).response().resourceId();
            var commitGate = new CommitGate();
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var cancellation = executor.submit(() -> cancel(cancelled, student, commitGate));
                try {
                    await(commitGate.admitted);
                    assertEquals(2, count("SELECT count(*) FROM registrations WHERE term_id=? AND status='ACTIVE'", term.id()));
                    awaitDatabaseTime(deadline(term.id()));
                    var closing = executor.submit(() -> close(term.id()));
                    awaitTermWait("FOR UPDATE");
                    assertFalse(closing.isDone());
                    commitGate.finish.countDown();
                    cancellation.get(5, TimeUnit.SECONDS);
                    assertSnapshot(term.id(), closing.get(5, TimeUnit.SECONDS), 1);
                } finally {
                    commitGate.finish.countDown();
                }
            }
            assertEquals(1, count("SELECT count(*) FROM registrations WHERE registration_id=? AND status='ACTIVE'", survivor));
            cancel(cancelled, student, new JdbcTransactionManager(dataSource));
            assertEquals(1, count("""
                    SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='EnrollmentCancelled.v1'
                    """, cancelled));
        }

        @Test
        void concurrentCloseOneEvent() throws Exception {
            var term = dueReady();
            var commitGate = new CommitGate();
            var competing = new TermOpenService.Actor(actor.issuer(), actor.subject(), UUID.randomUUID());
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var first = executor.submit(() -> new TermCloseService(terms, new TermOpenedOutbox(jdbc), commitGate)
                        .close(term.id(), actor));
                try {
                    await(commitGate.admitted);
                    var second = executor.submit(() -> command().close(term.id(), competing));
                    awaitTermWait("FOR UPDATE");
                    commitGate.finish.countDown();
                    var result = first.get(5, TimeUnit.SECONDS);
                    var replay = second.get(5, TimeUnit.SECONDS);
                    assertEquals(result.closureId(), replay.closureId());
                    assertEquals(result.version(), replay.version());
                    assertEquals(result.closedAt(), replay.closedAt());
                    assertEquals(result.snapshotHash(), replay.snapshotHash());
                    assertEquals(result.registrationCount(), replay.registrationCount());
                } finally {
                    commitGate.finish.countDown();
                }
            }
            assertEquals(1, closeEvents(term.id()));
        }

        @Test
        void neverOpenedEmpty() throws Exception {
            var term = dueReady();
            var closed = close(term.id());
            assertSnapshot(term.id(), closed, 0);
            assertEquals(3, closed.version());
            assertEquals(EMPTY_HASH, closed.snapshotHash());
            var body = closeEvent(term.id());
            assertTrue(body.required("data").required("openedAt").isNull());
            assertEquals("CLOSED", termStatus(term.id()));
        }

        @Test
        void lateReadyCloses() throws Exception {
            var term = dueReady();
            assertEquals(1, count("SELECT count(*) FROM enrollment_terms WHERE term_id=? AND ready_at>registration_close_at", term.id()));
            var open = new TermOpenService(terms, new TermOpenedOutbox(jdbc), new JdbcTransactionManager(dataSource));
            assertEquals("REGISTRATION_CLOSED",
                    assertThrows(TermOpenService.Rejected.class, () -> open.open(term.id(), actor)).code());
            var closed = close(term.id());
            assertSnapshot(term.id(), closed, 0);
            assertEquals("REGISTRATION_CLOSED",
                    assertThrows(TermOpenService.Rejected.class, () -> open.open(term.id(), actor)).code());
            assertEquals(0, count("""
                    SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='TermRegistrationOpened.v1'
                    """, term.id()));
        }

        @Test
        void activeCancelAfterClose() throws Exception {
            var term = creation.openTerm(List.of(candidate()), Duration.ofSeconds(3));
            UUID student = UUID.randomUUID();
            UUID id = creation.register(creation.request(term.sections().getFirst(), student)).response().resourceId();
            awaitDatabaseTime(deadline(term.id()));
            var closed = close(term.id());
            assertEquals(Failure.REGISTRATION_CLOSED,
                    assertThrows(Rejected.class, () -> cancel(id, student, new JdbcTransactionManager(dataSource))).failure());
            assertSnapshot(term.id(), closed, 1);
            assertEquals(1, count("SELECT used_seats FROM seat_ledger WHERE section_id=?", term.sections().getFirst().id()));
            assertEquals(3, count("SELECT credits FROM student_term_state WHERE student_id=? AND term_id=?", student, term.id()));
            assertEquals(0, count("""
                    SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='EnrollmentCancelled.v1'
                    """, id));
        }

        private RegistrationIT.Candidate candidate() {
            return creation.candidate(UUID.randomUUID(), 3, 4, "09:00:00", "10:00:00");
        }

        private RegistrationIT.OpenTerm dueReady() throws Exception {
            return creation.prepareTerm(List.of(candidate()), Duration.ofSeconds(-2), false);
        }

        private TermCloseService command() {
            return new TermCloseService(terms, new TermOpenedOutbox(jdbc), new JdbcTransactionManager(dataSource));
        }

        private TermCloseService.Closed close(UUID term) {
            return command().close(term, actor);
        }

        private void cancel(UUID id, UUID student, JdbcTransactionManager transactions) {
            var cancellation = new RegistrationCancellation(new RegistrationRepository(jdbc), terms,
                    new EnrollmentCreatedOutbox(jdbc), transactions);
            cancellation.cancel(id, new RegistrationCancellation.Actor(actor.issuer(), student.toString(), UUID.randomUUID()),
                    () -> student);
        }

        private int closeEvents(UUID term) {
            return count("SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='TermRegistrationClosed.v1'", term);
        }

        private JsonNode closeEvent(UUID term) {
            return JSON.readTree(jdbc.queryForObject("""
                    SELECT payload::text FROM outbox_events WHERE aggregate_id=? AND event_type='TermRegistrationClosed.v1'
                    """, String.class, term));
        }

        private void assertSnapshot(UUID term, TermCloseService.Closed closed, int expectedCount) {
            String canonicalRows = jdbc.queryForObject("""
                    SELECT coalesce(jsonb_agg(jsonb_build_object('registrationId',registration_id,'studentId',student_id,
                        'termId',term_id,'sectionId',section_id,'courseId',course_id,'courseCode',course_code,'credits',credits)
                        ORDER BY registration_id), '[]'::jsonb)::text FROM registrations WHERE term_id=? AND status='ACTIVE'
                    """, String.class, term);
            assertEquals(expectedCount, closed.registrationCount());
            assertEquals(InboxEventValidator.canonicalHash(JSON.readTree(canonicalRows)), closed.snapshotHash());
            assertEquals(1, count("""
                    SELECT count(*) FROM enrollment_terms WHERE term_id=? AND lifecycle_status='CLOSED' AND lifecycle_version=?
                        AND closure_id=? AND closed_at=? AND final_registration_count=? AND final_snapshot_hash=?
                    """, term, closed.version(), closed.closureId(), closed.closedAt(), expectedCount, closed.snapshotHash()));
            var event = closeEvent(term);
            var data = event.required("data");
            assertEquals("TermRegistrationClosed.v1", event.required("eventType").asString());
            assertEquals(term.toString(), event.required("aggregateId").asString());
            assertEquals("EnrollmentTerm", event.required("aggregateType").asString());
            assertEquals("enrollment-service", event.required("producer").asString());
            assertEquals(actor.correlation().toString(), event.required("correlationId").asString());
            assertEquals(closed.version(), event.required("aggregateVersion").asLong());
            assertEquals(term.toString(), data.required("termId").asString());
            assertEquals("CLOSED", data.required("status").asString());
            assertEquals(closed.version(), data.required("termVersion").asLong());
            assertEquals(closed.closureId().toString(), data.required("closureId").asString());
            assertEquals(expectedCount, data.required("registrationCount").asInt());
            assertEquals(closed.snapshotHash(), data.required("snapshotHash").asString());
            assertEquals(closed.closedAt().toInstant().toString(), data.required("closedAt").asString());
            assertEquals(data.required("closedAt"), event.required("occurredAt"));
            assertEquals(1, count("""
                    SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='TermRegistrationClosed.v1'
                        AND routing_key='university.enrollment.term-closed.v1' AND payload_hash=?
                    """, term, InboxEventValidator.canonicalHash(event)));
        }

        private Instant deadline(UUID term) {
            return jdbc.queryForObject("SELECT registration_close_at FROM enrollment_terms WHERE term_id=?",
                    OffsetDateTime.class, term).toInstant();
        }

        private void awaitDatabaseTime(Instant point) throws Exception {
            while (terms.clock().toInstant().isBefore(point)) Thread.sleep(10);
        }

        private void awaitTermWait(String lock) throws Exception {
            long until = System.nanoTime() + Duration.ofMillis(800).toNanos();
            while (count("""
                    SELECT count(*) FROM pg_stat_activity WHERE usename=current_user AND wait_event_type='Lock'
                        AND query LIKE ?
                    """, "%FROM enrollment_terms WHERE term_id=%" + lock + "%") == 0) {
                assertTrue(System.nanoTime() < until, "Missing term lock waiter for " + lock);
                Thread.sleep(5);
            }
        }

        private final class CommitGate extends JdbcTransactionManager {
            private final CountDownLatch admitted = new CountDownLatch(1);
            private final CountDownLatch finish = new CountDownLatch(1);

            private CommitGate() {
                super(dataSource);
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                if (!status.isReadOnly()) {
                    admitted.countDown();
                    await(finish);
                }
                super.doCommit(status);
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
