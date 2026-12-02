package vn.sdu.enrollment.adapters.messaging;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class EnrollmentInboxIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final JsonMapper JSON = new JsonMapper();
    private static final UUID LEGACY = UUID.randomUUID();
    private static final String HASH = "a".repeat(64);
    private static PostgreSQLContainer<?> postgres;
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
    }

    @AfterAll
    static void close() {
        if (postgres != null) postgres.stop();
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

    private static void verifyState(String state, org.junit.jupiter.api.function.Executable sql) {
        var denied = assertThrows(org.springframework.dao.DataAccessException.class, sql);
        assertEquals(state, ((java.sql.SQLException) denied.getMostSpecificCause()).getSQLState());
    }
}
