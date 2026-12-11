package vn.sdu.infrastructure;

import com.rabbitmq.client.AMQP;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.testcontainers.containers.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class IntegrationIngressFixture implements AutoCloseable {
    static final String INGRESS = "sdu.integration.events.v1";
    static final String DLQ = "sdu.integration.dlq.v1";
    static final String CREATED = "university.enrollment.created.v1";
    static final String CANCELLED = "university.enrollment.cancelled.v1";
    static final String PAYMENT = "university.billing.payment-recorded.v1";
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private final Path directory;
    private final BillingSchemaDatabase database;
    final CoreRecoveryBroker rabbit;
    private final boolean ownsBroker;
    private PostgreSQLContainer<?> postgres;
    private Process esb;
    private Path output;
    private String url;

    IntegrationIngressFixture(Path directory) {
        this(directory, new CoreRecoveryBroker(directory.resolve("broker")), true);
    }

    IntegrationIngressFixture(Path directory, CoreRecoveryBroker rabbit) {
        this(directory, rabbit, false);
    }

    private IntegrationIngressFixture(Path directory, CoreRecoveryBroker rabbit, boolean ownsBroker) {
        this.directory = directory;
        database = new BillingSchemaDatabase(directory);
        this.rabbit = rabbit;
        this.ownsBroker = ownsBroker;
    }

    void start() throws Exception {
        start(false);
    }

    void start(boolean trackCommitTimestamps) throws Exception {
        postgres = database.postgres();
        if (trackCommitTimestamps) {
            postgres.withCommand("postgres", "-c", "track_commit_timestamp=on",
                    "-c", "fsync=on", "-c", "synchronous_commit=on");
        }
        postgres.start();
        url = "jdbc:postgresql://%s:%d/integration_db".formatted(postgres.getHost(), postgres.getMappedPort(5432));
        Flyway.configure().dataSource(url, "integration_migration",
                        Files.readString(directory.resolve("integration_migration")))
                .locations("filesystem:" + ROOT.resolve("integrations/camel-esb/src/main/resources/db/migration"))
                .failOnMissingLocations(true).load().migrate();
        if (ownsBroker) rabbit.start();
    }

    void launch() throws Exception {
        launch(Map.of());
    }

    void launch(Map<String, String> settings) throws Exception {
        launch(settings, null);
    }

    void launch(Map<String, String> settings, Class<?> fixture) throws Exception {
        output = directory.resolve("esb.log");
        esb = startProcess(settings, fixture, output);
    }

    AutoCloseable anotherConsumer() throws Exception {
        var process = startProcess(Map.of(), null, directory.resolve("second-consumer.log"));
        return () -> stop(process);
    }

    private Process startProcess(Map<String, String> settings, Class<?> fixture, Path log) throws Exception {
        var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var jar = ROOT.resolve("integrations/camel-esb/target/camel-esb-0.1.0-SNAPSHOT.jar");
        var command = fixture == null
                ? new ProcessBuilder(java, "-Xmx256m", "-jar", jar.toString(), "--server.port=0")
                : new ProcessBuilder(java, "-Xmx256m", "-Duser.timezone=UTC", "-Dloader.main=" + fixture.getName(),
                        "-Dloader.path=" + fixture.getProtectionDomain().getCodeSource().getLocation().toURI(),
                        "-cp", jar.toString(), "org.springframework.boot.loader.launch.PropertiesLauncher",
                        "--server.port=0");
        command.redirectErrorStream(true).redirectOutput(log.toFile());
        command.environment().putAll(rabbit.environment("integration"));
        command.environment().putAll(Map.of("SDU_INTEGRATION_JDBC_URL", url,
                "SDU_INTEGRATION_DB_PASSWORD_FILE", directory.resolve("integration_runtime").toString(),
                "SDU_INTEGRATION_INBOX_ENABLED", "true"));
        command.environment().putAll(settings);
        var process = command.start();
        try {
            BillingInboxFixture.await("packaged Camel ESB startup", () -> {
                if (!process.isAlive()) throw new AssertionError(Files.readString(log));
                return Files.readString(log).contains("Started " +
                        (fixture == null ? "IntegrationApplication" : fixture.getSimpleName()));
            });
            return process;
        } catch (Exception | AssertionError failure) {
            stop(process);
            throw failure;
        }
    }

    void kill() throws Exception {
        if (esb != null) {
            esb.destroyForcibly();
            if (!esb.waitFor(5, TimeUnit.SECONDS)) throw new AssertionError("ESB did not stop");
            esb = null;
        }
    }

    String origin() throws Exception {
        var port = java.util.regex.Pattern.compile("Netty started on port (\\d+)").matcher(Files.readString(output));
        if (!port.find()) throw new AssertionError("Missing ESB HTTP port in " + output);
        return "http://localhost:" + port.group(1);
    }

    double metric(String name) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(origin() + "/actuator/metrics/" + name))
                .timeout(Duration.ofSeconds(5)).build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), name);
        return JSON.readTree(response.body()).required("measurements").required(0).required("value").asDouble();
    }

    static ObjectNode event(String name) {
        return (ObjectNode) JSON.readTree(ROOT.resolve("contracts/examples/" + name + "-v1.json").toFile());
    }

    void publish(String route, ObjectNode event) throws Exception {
        var properties = new AMQP.BasicProperties.Builder().deliveryMode(2).contentType("application/json")
                .contentEncoding("UTF-8").type(event.required("eventType").asString())
                .messageId(event.required("eventId").asString())
                .correlationId(event.required("correlationId").asString()).build();
        try (var connection = rabbit.connect(); var channel = connection.createChannel()) {
            rabbit.replay(channel, route, properties, JSON.writeValueAsBytes(event));
        }
    }

    Connection connect() throws Exception {
        return database.connect(postgres, "integration_db", "integration_migration");
    }

    Connection connectRuntime() throws Exception {
        return database.connect(postgres, "integration_db", "integration_runtime");
    }

    void execute(String sql) throws Exception {
        try (var connection = connect(); var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    Object scalar(String sql, Object... args) throws Exception {
        try (var db = connect(); var statement = db.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getObject(1) : null;
            }
        }
    }

    void update(String sql, Object... args) throws Exception {
        try (var db = connect(); var statement = db.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
            statement.executeUpdate();
        }
    }

    void awaitReceipt(ObjectNode event, String outcome) throws Exception {
        var id = BillingInboxFixture.id(event, "eventId");
        BillingInboxFixture.await("receipt " + id,
                () -> outcome.equals(scalar("SELECT outcome FROM inbox_events WHERE event_id=?", id)));
        assertEquals(1L, scalar("SELECT count(*) FROM inbox_events WHERE event_id=?", id));
    }

    void awaitDead(ObjectNode event, String code) throws Exception {
        var id = BillingInboxFixture.id(event, "eventId");
        BillingInboxFixture.await("dead message " + code,
                () -> code.equals(scalar("SELECT error_code FROM dead_messages WHERE event_id=? AND error_code=?",
                        id, code)));
    }

    void awaitDeliveryFailures(int expected) throws Exception {
        BillingInboxFixture.await("consumer observes the persistence failure", () -> {
            try (var lines = Files.lines(output)) {
                return lines.filter(line -> line.contains("Integration delivery delayed")).count() >= expected;
            }
        });
    }

    void awaitWorkerFailure() throws Exception {
        BillingInboxFixture.await("worker reports the rolled-back completion", () ->
                Files.readString(output).contains("Integration worker turn interrupted"));
    }

    void awaitReconciliationFailure() throws Exception {
        BillingInboxFixture.await("reconciliation reports the rolled-back completion", () ->
                Files.readString(output).contains("Integration reconciliation interrupted"));
    }

    @Override
    public void close() throws Exception {
        try {
            if (esb != null) stop(esb);
        } finally {
            try {
                if (ownsBroker) rabbit.close();
            } finally {
                if (postgres != null) postgres.stop();
            }
        }
    }

    private static void stop(Process process) throws InterruptedException {
        process.destroy();
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
    }
}
